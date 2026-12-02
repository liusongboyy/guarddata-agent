package com.liusongboyy.guarddata.service.onboard;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.check.CheckSuggester;
import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
import com.liusongboyy.guarddata.engine.check.SuggestedCheck;
import com.liusongboyy.guarddata.engine.datasource.MetaReader;
import com.liusongboyy.guarddata.engine.datasource.QueryExecutor;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import com.liusongboyy.guarddata.engine.profile.ColumnProfile;
import com.liusongboyy.guarddata.engine.profile.ColumnProfiler;
import com.liusongboyy.guarddata.engine.profile.DimensionSuggester;
import com.liusongboyy.guarddata.engine.profile.TableProfile;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 接入向导：选表 → 画像 → 确认（时间列 + 建议检查 + 维度候选）→ 落库。
 *
 * <h2>三步，两个接口</h2>
 *
 * <ol>
 *   <li>{@link #listTables} —— 列出数据源里可接入的表（人从这里选）</li>
 *   <li>{@link #preview} —— 对选中的表画像，一次产出三样东西：
 *       时间列候选、建议检查、维度候选。**一次画像**，不额外扫表</li>
 *   <li>{@link #commit} —— 落库：{@code gd_table} + {@code gd_table_column}
 *       + 勾选的 {@code gd_check}</li>
 * </ol>
 *
 * <h2>为什么时间列是必填</h2>
 *
 * <p>ADR-0003：时间分区裁剪是唯一能把检查成本从 O(表总量) 降到 O(单分区) 的手段。
 * 没声明的表接入后会全表扫——而"监控系统拖垮它监控的系统"是本产品最常见的
 * 生产事故。快照表（无时间列）必须显式勾 {@code snapshot}。
 *
 * <h2>为什么预览不落库</h2>
 *
 * <p>画像会真扫一次表。人可能来回改选、反复预览——每次都写库会留下一堆
 * 半配置的表，而那些表在检查调度里会被当成已接入。
 */
@Service
public class OnboardService {

    private static final Logger log = LoggerFactory.getLogger(OnboardService.class);

    /** 画像用的目标分区：昨天。今天的分区通常还没产出。 */

    /**
     * 画像窗口的天数（含结束日）。
     *
     * <h2>为什么不是一个分区</h2>
     *
     * <p>按单日画像时，日增量表一天可能只有几千行——此时 {@code region}
     * 这类列在单日内近乎全唯一（100 条记录覆盖 40 个区域），
     * 去重率 > 50%，于是**全部维度候选被排除**。
     *
     * <p>而维度候选的价值恰恰在"跨时间的稳定分布"。所以窗口取一周：
     * 既够看出低基数列，又不会扫太多。
     *
     * <h2>窗口是"最近 N 天"，不是"从 N 天前开始"</h2>
     *
     * <p>这里踩过一个坑：把结束日也设成 {@code now - N}，于是窗口整体
     * 往前偏移了 N 天——画像扫的是 {今天-13, 今天-7}，而那段时间通常
     * **根本没有数据**（表可能上周才接入）。结果每列都是 0 行，
     * 维度候选全空，而页面上看起来"画像成功了"。
     */
    private static final int PREVIEW_WINDOW_DAYS = 7;

    private final MetaReader metaReader;
    private final com.liusongboyy.guarddata.engine.datasource.EsMetaReader esMetaReader;
    private final QueryExecutor executor;
    private final DatasourceMapper datasourceMapper;
    private final OnboardMapper onboardMapper;

    public OnboardService(MetaReader metaReader,
                          com.liusongboyy.guarddata.engine.datasource.EsMetaReader esMetaReader,
                          @org.springframework.beans.factory.annotation.Qualifier("engineQueryExecutor")
            QueryExecutor executor,
                          DatasourceMapper datasourceMapper, OnboardMapper onboardMapper) {
        this.metaReader = metaReader;
        this.esMetaReader = esMetaReader;
        this.executor = executor;
        this.datasourceMapper = datasourceMapper;
        this.onboardMapper = onboardMapper;
    }

    /**
     * 列出数据源里可接入的表。
     *
     * <p>排除已接入的：重复接入会在 {@code gd_table} 上撞唯一键，
     * 而报错来得比"列表里就没有它"晚得多。
     */
    public List<MetaReader.TableMeta> listTables(long datasourceId) {
        var ds = datasourceMapper.selectById(datasourceId);
        if (ds == null) {
            throw new BusinessException(40400, "数据源不存在：id=" + datasourceId);
        }
        List<MetaReader.TableMeta> all = isElasticsearch(ds.dbType())
                ? esMetaReader.listTables(String.valueOf(datasourceId))
                : metaReader.listTables(String.valueOf(datasourceId));

        // **只保留连接默认库里的表。**
        //
        // 连接串不带库名时（jdbc:mysql://host:port），MySQL 驱动的 getTables
        // 会把实例里所有库的表一起返回——包括监控系统自己的 guarddata_ask。
        // 那些表绝对不能出现在"可接入"列表里：接入它们等于让系统监控自己，
        // 而它的表结构随时会随版本变。
        String defaultSchema = schemaOfUrl(ds.url());
        if (defaultSchema != null) {
            // schema 为空的表也**不能**放行：MySQL 驱动在连接带了库名时
            // 仍会对部分表返回 null schema（视图、某些系统视图）。
            // 放行它们的后果是列表里混进 information_schema 与
            // performance_schema 的上百张表——人根本找不到自己要接入的那张。
            all = all.stream()
                    .filter(t -> t.schema() != null
                            && defaultSchema.equalsIgnoreCase(t.schema()))
                    .toList();
        }

        List<String> taken = onboardMapper.selectOnboardedTables(datasourceId);
        return all.stream()
                .filter(t -> !taken.contains(t.name().toLowerCase(java.util.Locale.ROOT)))
                .toList();
    }

    /**
     * 从 JDBC URL 里取库名。
     *
     * <p>{@code jdbc:mysql://host:port/dbname?params} → {@code dbname}。
     * 取不到返回 null（此时不做过滤，行为与之前一致）。
     */
    static String schemaOfUrl(String url) {
        if (url == null) {
            return null;
        }
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return null;
        }
        int slash = url.indexOf('/', scheme + 3);
        if (slash < 0) {
            return null;
        }
        int q = url.indexOf('?', slash);
        String db = q < 0 ? url.substring(slash + 1) : url.substring(slash + 1, q);
        return db.isBlank() ? null : db;
    }

    /**
     * 画像预览。**会真扫一次表**，但不落库。
     *
     * @param datasourceId 数据源
     * @param schema       所属库；null 用连接默认库
     * @param table        物理表名
     * @param timeColumn   时间列；null 表示前端的"快照表"选择
     * @param targetDay    画像用的分区；null 默认昨天
     */
    public Preview preview(long datasourceId, String schema, String table,
                           String timeColumn, LocalDate targetDay) {
        requireDatasource(datasourceId);
        if (table == null || table.isBlank()) {
            throw new BusinessException(40000, "请选择表");
        }
        boolean snapshot = timeColumn == null || timeColumn.isBlank();
        LocalDate day = targetDay == null
                ? LocalDate.now().minusDays(1) : targetDay;

        SqlDialect dialect = dialectOf(datasourceId);
        // ES 没有 schema 概念，走它自己的 DESCRIBE 路径
        List<MetaReader.ColumnMeta> columns = isElasticsearch(dialectOf(datasourceId).id())
                ? esMetaReader.listColumns(String.valueOf(datasourceId), table)
                : metaReader.listColumns(String.valueOf(datasourceId), schema, table);
        // 首次画像（人还没选时间列）时，若存在时间列候选，就用第一个候选画像。
        //
        // 不这么做的话：画像按全表跑（昂贵的全表扫描），而建议检查的口径
        // 会写成"本表未声明时间列（快照表）"——**与人看到的候选列表矛盾**。
        // 人选了 dt 之后才重画像，那时口径才对。中间那一段是误导。
        String candidateTimeColumn = columns.stream()
                .filter(OnboardService::looksLikeTime)
                .map(MetaReader.ColumnMeta::name)
                .findFirst()
                .orElse(null);
        String effectiveTimeColumn = (timeColumn == null || timeColumn.isBlank())
                ? candidateTimeColumn : timeColumn;
        boolean isSnapshot = snapshot && effectiveTimeColumn == null;
        if (columns.isEmpty()) {
            throw new BusinessException(40000,
                    "表「%s」读不到任何列。请确认表名与库名，以及账号是否有权限".formatted(table));
        }

        // ── 一次画像：所有列的去重数与空值数 ──
        List<ColumnProfiler.ColumnSpec> specs = columns.stream()
                .map(c -> new ColumnProfiler.ColumnSpec(
                        c.name(), c.type(), c.nullable(), c.primary()))
                .toList();
        // 画像是**最近一周**的范围，结束日是所选分区：见 PREVIEW_WINDOW_DAYS
        LocalDate fromDay = day.minusDays(PREVIEW_WINDOW_DAYS - 1);
        List<ColumnProfile> profiles;
        try {
            profiles = new ColumnProfiler(executor, dialect)
                    .profileRange(String.valueOf(datasourceId), schema, table,
                            isSnapshot ? null : effectiveTimeColumn,
                            isSnapshot ? null : fromDay,
                            isSnapshot ? null : day, specs);
        } catch (RuntimeException e) {
            // 画像失败要明说原因（权限、表名、类型不支持），
            // 而不是给一个空列表让人以为"这张表没有问题"
            throw new BusinessException(40002,
                    "画像失败（表「%s」）：%s".formatted(table, firstLine(e.getMessage())));
        }

        // ── 三样东西从同一份画像里产出 ──
        // 时间列不做维度候选：按天拆不是归因要的维度，那是时间窗口本身
        List<ColumnProfile> forDims = pickProfiles(profiles, columns).stream()
                .filter(p -> !p.column().equalsIgnoreCase(
                        effectiveTimeColumn == null ? "" : effectiveTimeColumn))
                .toList();
        List<DimensionSuggester.Candidate> dims = DimensionSuggester.rank(forDims);
        TableProfile tableProfile = new TableProfile(table, schema,
                pickProfiles(profiles, columns), !isSnapshot, effectiveTimeColumn);
        List<SuggestedCheck> checks = CheckSuggester.suggest(tableProfile);

        // ── 时间列候选：从画像里找"看起来像时间"的列 ──
        List<TimeColumnCandidate> timeCandidates = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            MetaReader.ColumnMeta c = columns.get(i);
            // 时间列必须能比较。ES 的 text 字段被分词，范围比较静默返回 0 行，
            // 所以只把 .keyword（或本身就是 keyword/date）的列作为候选
            if (looksLikeTime(c) && isComparable(c)) {
                ColumnProfile p = profiles.size() > i ? profiles.get(i) : null;
                timeCandidates.add(new TimeColumnCandidate(
                        c.name(), c.type(),
                        p == null || p.distinctCount() == null ? null : p.distinctCount(),
                        null));
            }
        }

        // **ordinal 必须是真实的列位置，不能是 0。**
        //
        // 结构变更检测靠它判断"列顺序有没有变"。全部写 0 会让读取时的
        // ORDER BY ordinal_position 退化成按列名排序，于是每次比对都报
        // 「列顺序变化」——一个恒假的告警，而它看起来像真消息。
        // 实测踩到：接入 fact_order 后第一次跑结构变更就报 FAIL。
        List<ColumnView> columnViews = new ArrayList<>(profiles.size());
        for (int i = 0; i < profiles.size(); i++) {
            columnViews.add(toColumnView(profiles.get(i), i + 1));
        }
        return new Preview(table, schema, isSnapshot, day.toString(),
                columnViews, timeCandidates, checks, dims);
    }

    /**
     * 落库。
     *
     * <p>三张表在一个事务里写：{@code gd_table}、{@code gd_table_column}、
     * 勾选的 {@code gd_check}。分开写的话中途失败会留下一张"已接入但没有检查"
     * 的表——它在调度里看起来一切正常，只是永远不产出事件。
     */
    @Transactional
    public long commit(CommitRequest req, String actor) {
        requireDatasource(req.datasourceId());
        if (req.table() == null || req.table().isBlank()) {
            throw new BusinessException(40000, "请选择表");
        }
        if (!req.snapshot() && (req.timeColumn() == null || req.timeColumn().isBlank())) {
            throw new BusinessException(40000,
                    "请选择时间列，或勾选「这是一张没有时间列的纯快照表」——"
                            + "不声明时间列会让每次检查都全表扫描");
        }

        // 重复接入检查
        if (onboardMapper.countByTable(req.datasourceId(), req.schema(), req.table()) > 0) {
            throw new BusinessException(40900,
                    "表「%s」已经接入过。请到「检查」页查看它的监控配置".formatted(req.table()));
        }

        Map<String, Object> table = new LinkedHashMap<>();
        table.put("datasourceId", req.datasourceId());
        table.put("schemaName", req.schema());
        table.put("tableName", req.table());
        table.put("label", req.label());
        table.put("comment", req.comment());
        table.put("timeColumn", req.snapshot() ? null : req.timeColumn());
        table.put("partitionMode", req.snapshot() ? "NONE" : req.partitionMode());
        table.put("isSnapshot", req.snapshot());
        table.put("primaryKey", req.primaryKey());
        // ES 的索引名模式：**保存后每次检查都靠它定位索引**。
        // 关系库传 null，那三列在库里是 NULL
        table.put("esIndexKind", blankToNull(req.esIndexKind()));
        table.put("esIndexTemplate", blankToNull(req.esIndexTemplate()));
        table.put("esDateFormat", blankToNull(req.esDateFormat()));
        table.put("createdBy", actor);
        onboardMapper.insertTable(table);
        long tableId = ((Number) table.get("id")).longValue();

        // 列快照 + 维度确认
        for (ColumnView c : req.columns() == null ? List.<ColumnView>of() : req.columns()) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("tableId", tableId);
            col.put("columnName", c.name());
            col.put("ordinalPosition", c.ordinal());
            col.put("dataType", c.dataType());
            col.put("nullable", c.nullable());
            col.put("primaryKey", c.primaryKey());
            col.put("comment", c.comment());
            col.put("distinctCount", c.distinctCount());
            col.put("nullCount", c.nullCount());
            col.put("totalRows", c.totalRows());
            col.put("dimensionCandidate", c.dimensionCandidate());
            col.put("dimensionRank", c.dimensionRank());
            col.put("dimensionSelected", c.dimensionSelected());
            onboardMapper.insertColumn(col);
        }

        // 勾选的检查
        int created = 0;
        for (CheckDraft c : req.checks() == null ? List.<CheckDraft>of() : req.checks()) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("tableId", tableId);
            check.put("name", c.name());
            check.put("kind", c.columnName() == null ? "TABLE" : "COLUMN");
            check.put("columnName", c.columnName());
            check.put("metricJson", c.metricJson());
            check.put("detectJson", c.detectJson());
            check.put("caliber", c.caliber());
            check.put("severity", "FAIL");
            check.put("scheduleJson", c.scheduleJson());
            check.put("createdBy", actor);
            onboardMapper.insertCheck(check);
            created++;
        }

        log.info("接入完成 tableId={} table={} 检查 {} 条", tableId, req.table(), created);
        return tableId;
    }

    // ── 辅助 ──

    /** ES 的类型标识。 */
    private static boolean isElasticsearch(String dbType) {
        if (dbType == null) {
            return false;
        }
        String t = dbType.trim().toUpperCase(java.util.Locale.ROOT);
        return t.equals("ELASTICSEARCH") || t.equals("ES");
    }

    private void requireDatasource(long id) {
        if (datasourceMapper.selectById(id) == null) {
            throw new BusinessException(40400, "数据源不存在：id=" + id);
        }
    }

    private SqlDialect dialectOf(long datasourceId) {
        var def = datasourceMapper.selectById(datasourceId);
        if (def == null) {
            throw new BusinessException(40400, "数据源不存在：id=" + datasourceId);
        }
        return SqlDialects.of(def.dbType());
    }

    /**
     * 把画像结果与列元数据对齐。
     *
     * <p>画像返回的顺序与传入的 columns 一致，所以按下标对齐。
     * 用名字对齐会更"稳"，但两边都来自同一次
     * {@code listColumns} 调用，下标不会有偏差。
     */
    private static List<ColumnProfile> pickProfiles(List<ColumnProfile> profiles,
                                                    List<MetaReader.ColumnMeta> columns) {
        List<ColumnProfile> out = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            if (i < profiles.size()) {
                out.add(profiles.get(i));
            }
        }
        return out;
    }

    /**
     * 列看起来像时间列吗。只做候选提示，最终由人选。
     *
     * <h2>为什么名字也要参与判断</h2>
     *
     * <p>ES 里的时间字段经常是 {@code text}（甚至 {@code keyword}）类型——
     * 那是写入方没有用 date mapping 造成的，很常见。只看类型会全部漏掉，
     * 于是接入向导里一个时间列候选都没有，而人看着 `time` 这个列名
     * 却选不了（因为没有候选）。
     *
     * <p>实测的集群就是这样：字段名 {@code time}、类型 {@code VARCHAR}。
     */
    static boolean looksLikeTime(MetaReader.ColumnMeta c) {
        String type = c.type() == null ? "" : c.type().toLowerCase(java.util.Locale.ROOT);
        String mapping = c.mapping() == null ? "" : c.mapping().toLowerCase(java.util.Locale.ROOT);
        String name = c.name() == null ? "" : c.name().toLowerCase(java.util.Locale.ROOT);
        // 去掉 .keyword 后缀：time.keyword 与 time 是同一列的两种形态，
        // 只保留可比较的那个（.keyword）
        String base = name.endsWith(".keyword")
                ? name.substring(0, name.length() - ".keyword".length()) : name;

        // **名字像时间，类型却不是可比的日期/字符串——不能当时间列。**
        //
        // 实测踩到：某 ES 索引里有 `bill_time`（float，营业时间的小时数如 14.5）
        // 和 `biz_date`（datetime）。旧判据只看名字以 `_time` 结尾，
        // 于是选中了 `bill_time`，画像发出
        // `range: {bill_time: {from: "2026-11-23"}}` —— 对 float 做日期范围查询，
        // ES 直接 400 `failed to create query`。而报错信息里没有 `bill_time`
        // 之外的线索，接入向导只显示"画像失败"。
        //
        // 数值类型明确排除：时间列必须能和时间做比较。ES 里字符串
        // （keyword/text）是常见的时间列载体（写入方没用 date mapping），
        // 所以不能一律要求 date 类型。
        if (isNumeric(type) && !type.contains("date") && !type.contains("timestamp")) {
            return false;
        }
        if (type.contains("date") || type.contains("timestamp")
                || mapping.equals("date") || mapping.contains("date")) {
            return true;
        }
        // 走到这里类型不是日期。只有名称明确像日期时才接受——
        // 且不再接受 `_time` 后缀：`xxx_time` 在 ES 里常是数值（小时/耗时）
        // 名字像日期的接受。**`_time` 后缀刻意不再接受**：ES 里 `xxx_time`
        // 常是数值（营业小时、耗时），见方法注释。
        //
        // `yw` / `ym` 是业务上把「年周」「年月」存成字符串的列（实测这个集群
        // 的周/月索引就是这样：yw=202647、ym=202610）。它们不是日期类型，
        // 名字也不带 date，但确实是这条索引唯一的时间维度。
        return base.equals("dt") || base.equals("date")
                || base.equals("@timestamp") || base.endsWith("_date")
                || base.equals("created_at") || base.equals("updated_at")
                || base.endsWith("_dt")
                || base.equals("yw") || base.equals("ym") || base.equals("year_week")
                || base.equals("year_month");
    }

    /** ES 的 SQL 类型与关系库的类型都覆盖：int/bigint/float/double/decimal/real。 */
    private static boolean isNumeric(String type) {
        return type.contains("int") || type.contains("long") || type.contains("float")
                || type.contains("double") || type.contains("decimal")
                || type.contains("numeric") || type.contains("real")
                || type.contains("short") || type.contains("byte");
    }

    /**
     * @param ordinal 1 起的列位置。**不能写死 0**——结构变更检测靠它判断顺序
     */
    private static ColumnView toColumnView(ColumnProfile p, int ordinal) {
        return new ColumnView(p.column(), ordinal, p.dataType(), p.nullable(), p.primaryKey(),
                null, p.distinctCount(), p.nullCount(), p.totalRows(),
                false, null, false);
    }

    /**
     * 这一列能不能直接做范围比较。
     *
     * <p>关系库全部可以。ES 的 text 字段被分词了，必须用 .keyword——
     * 而 {@code looksLikeTime} 已接受 {@code time.keyword} 这种形态，
     * 所以这里只需要排除"名字是 time 但它是 text 且没有 .keyword 版本"的情况。
     */
    private static boolean isComparable(MetaReader.ColumnMeta c) {
        String name = c.name() == null ? "" : c.name().toLowerCase(java.util.Locale.ROOT);
        String mapping = c.mapping() == null ? "" : c.mapping().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".keyword")) {
            return true;
        }
        // text 类型且它自己就是那一位（没有 .keyword 兄弟可选中）：
        // 仍允许——否则用户完全选不到时间列。但要提示
        return !"text".equals(mapping);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "未知错误";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    // ── 传输对象 ──

    /** 画像预览结果。 */
    public record Preview(
            String table, String schema, boolean snapshot, String previewDay,
            List<ColumnView> columns,
            List<TimeColumnCandidate> timeColumnCandidates,
            List<SuggestedCheck> suggestedChecks,
            List<DimensionSuggester.Candidate> dimensionCandidates
    ) {
    }

    public record TimeColumnCandidate(String name, String dataType, Long distinctCount,
                                      String note) {
    }

    /**
     * 列的一行。既用于预览返回，也用于提交时的入参——
     * 同一形状省掉两份 DTO 与一次手工搬运。
     */
    public record ColumnView(
            String name, int ordinal, String dataType, boolean nullable, boolean primaryKey,
            String comment, Long distinctCount, Long nullCount, Long totalRows,
            boolean dimensionCandidate, Integer dimensionRank, boolean dimensionSelected
    ) {
    }

    public record CheckDraft(
            String name, String columnName, String metricJson, String detectJson,
            String caliber, String scheduleJson
    ) {
    }

    /** 提交请求。 */
    public record CommitRequest(
            long datasourceId, String schema, String table, String label, String comment,
            String timeColumn, boolean snapshot, String partitionMode, String primaryKey,
            List<ColumnView> columns, List<CheckDraft> checks,
            /** ES 专用：WILDCARD / DATED；关系库传 null */
            String esIndexKind,
            /** ES 专用：索引名模式，如 sk_traffic_pos_day_* */
            String esIndexTemplate,
            /** ES 专用：DATED 的日期格式，如 yyyyMMdd */
            String esDateFormat
    ) {
    }
}
