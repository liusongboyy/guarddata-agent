package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
import com.liusongboyy.guarddata.engine.datasource.QueryExecutor;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/**
 * 试跑：**保存之前**真的对业务库发一次查询。
 *
 * <h2>为什么必须有它</h2>
 *
 * <p>保存时的 {@code MetricExpressionValidator} 只能做静态检查（只读、只引用本表、
 * 不碰时间列、必须有聚合）。它**看不到真正的问题**：列名拼错、函数在目标库上
 * 不存在、类型不匹配——这些只有真的跑一次才知道。
 *
 * <p>而没有试跑时，这些错误的发现时机是**第二天调度跑了之后**，症状是界面上的
 * 「监控失效」。用户会以为业务库出了问题，实际是自己昨天写错了一个列名。
 * 这是本产品最忌讳的失败形态：错误指向的地方与真实原因相距很远。
 *
 * <h2>与「立即执行」的区别</h2>
 *
 * <table>
 *   <tr><th></th><th>试跑（本类）</th><th>立即执行（{@link CheckRunService}）</th></tr>
 *   <tr><td>前提</td><td>检查**还没保存**</td><td>检查已存在且启用</td></tr>
 *   <tr><td>写库</td><td><b>不写</b>任何表</td><td>写 run / 指标点 / 异常 / 事件</td></tr>
 *   <tr><td>判定</td><td>不做（没有基线）</td><td>算基线并判定</td></tr>
 *   <tr><td>回答</td><td>"这条 SQL 跑得通吗，取到什么值"</td><td>"这次检查的结果是什么"</td></tr>
 * </table>
 *
 * <p>刻意不复用 {@code runOnce}：那个方法要检查 id、要 enabled、要落库，
 * 而这些在"保存前"都不存在。硬塞进去会变成一堆 {@code if (试跑)}——
 * 那正是把两种语义混在一个方法里的典型后果。
 */
@Service
public class CheckTryRunService {

    private static final Logger log = LoggerFactory.getLogger(CheckTryRunService.class);

    /** 试跑默认查哪一天：昨天。与检查的默认业务时间偏移一致。 */
    private static final int DEFAULT_OFFSET_DAYS = -1;

    private final TableMapper tableMapper;
    private final DatasourceMapper datasourceMapper;
    private final CheckMapper checkMapper;
    private final QueryExecutor executor;

    /**
     * @param executor **必须用路由执行器**（{@code engineQueryExecutor}）：
     *                它按数据源类型分派到 JDBC 或 ES。注入成裸 {@code QueryExecutor}
     *                 会撞上三个同类型 Bean（jdbc / es / routing），启动即失败
     */
    public CheckTryRunService(
            TableMapper tableMapper, DatasourceMapper datasourceMapper,
            CheckMapper checkMapper,
            @org.springframework.beans.factory.annotation.Qualifier("engineQueryExecutor")
            QueryExecutor executor) {
        this.tableMapper = tableMapper;
        this.datasourceMapper = datasourceMapper;
        this.checkMapper = checkMapper;
        this.executor = executor;
    }

    /**
     * 试跑请求。字段与 {@link CheckSaveService.SaveRequest} 的指标部分一致。
     *
     * @param targetDay 业务时间；null 表示按 windowOffset 推断（默认昨天）
     */
    public record TryRequest(
            long tableId, String metricType, String columnName,
            String expression, String filter, LocalDate targetDay
    ) {
    }

    /**
     * 试跑结果。
     *
     * @param ok  是否成功。**失败不抛异常**——试跑的意义就是把错误告诉你，
     *            抛出去会被全局异常处理器变成一个通用 500
     * @param value       取到的值；失败或结果非标量时为 null
     * @param sql         实际执行的 SQL（含内联参数，用于对照）
     * @param elapsedMs   耗时
     * @param error       失败原因；成功时为 null
     * @param hint        针对失败原因给出的**下一步建议**（见 {@link #hintFor}）
     */
    public record TryResult(
            boolean ok, Double value, String sql, long elapsedMs,
            String error, String hint
    ) {
    }

    /**
     * 执行一次试跑。
     *
     * <p><b>不写库。</b>只发查询、取标量、返回。
     */
    public TryResult tryRun(TryRequest req) {
        if (req == null) {
            throw new BusinessException(40000, "试跑请求不能为空");
        }
        TableRow table = tableMapper.selectById(req.tableId());
        if (table == null) {
            throw new BusinessException(40400, "表不存在：id=" + req.tableId());
        }
        var ds = datasourceMapper.selectById(table.datasourceId());
        if (ds == null) {
            throw new BusinessException(40400,
                    "表「%s」所属的数据源不存在".formatted(table.tableName()));
        }

        String metricType = req.metricType() == null ? "" : req.metricType().trim();
        if (metricType.isEmpty()) {
            throw new BusinessException(40000, "指标类型不能为空");
        }

        LocalDate day = req.targetDay() != null
                ? req.targetDay()
                : LocalDate.now().plusDays(DEFAULT_OFFSET_DAYS);

        MetricSqlRenderer renderer = new MetricSqlRenderer(SqlDialects.of(ds.dbType()));
        RenderedSql sql;
        try {
            sql = render(renderer, table, req, day);
        } catch (RuntimeException e) {
            // 渲染失败（如延迟检查没有时间列）是配置问题，不是执行问题。
            // 同样不抛——试跑要把它当成"结果"告诉用户
            return new TryResult(false, null, null, 0L, e.getMessage(),
                    "这是配置与表结构不一致，不是 SQL 语法问题");
        }

        long t0 = System.currentTimeMillis();
        try {
            SqlExecutor.Execution exec =
                    executor.execute(String.valueOf(table.datasourceId()), sql);
            long elapsed = System.currentTimeMillis() - t0;
            Double value = exec.result().scalar();
            log.info("试跑成功 tableId={} type={} value={} 耗时 {}ms",
                    req.tableId(), metricType, value, elapsed);
            return new TryResult(true, value, sql.displaySql(), elapsed, null, null);
        } catch (SqlExecutor.SqlExecutionException e) {
            long elapsed = System.currentTimeMillis() - t0;
            String msg = e.getMessage() == null ? "未知错误" : e.getMessage();
            log.warn("试跑失败 tableId={} type={}：{}", req.tableId(), metricType, msg);
            return new TryResult(false, null, sql.displaySql(), elapsed, msg, hintFor(msg));
        }
    }

    /**
     * 渲染成一条可执行的查询。
     *
     * <p>只支持能产出**单值**的类型。ENUM_SET 返回多行、SCHEMA_CHANGE 不发查询，
     * 两者都明确拒绝并说明原因——静默返回一个空值会让人以为"跑通了但没有数据"。
     */
    private RenderedSql render(MetricSqlRenderer renderer, TableRow table,
                               TryRequest req, LocalDate day) {
        String type = req.metricType().trim().toUpperCase(java.util.Locale.ROOT);
        String tableRef = resolveTableName(table, day);
        String timeColumn = table.snapshot() ? null : table.timeColumn();

        return switch (type) {
            case "ROW_COUNT" -> renderer.rowCount(tableRef, timeColumn, day, null);
            case "NULL_RATE" -> renderer.nullRate(tableRef, timeColumn,
                    columnRef(req, "NULL_RATE", table), day, null);
            case "DISTINCT_COUNT" -> renderer.distinctCount(tableRef, timeColumn,
                    columnRef(req, "DISTINCT_COUNT", table), day, null);
            case "FRESHNESS" -> renderer.freshnessSeconds(tableRef, null, timeColumn, day);
            case "EXPRESSION" -> renderer.expression(tableRef, timeColumn,
                    req.expression(), req.filter(), day, null);
            case "ENUM_SET", "SCHEMA_CHANGE" -> throw new IllegalArgumentException(
                    "%s 类型没有可试跑的单值 SQL：它%s。请保存后用「立即执行」验证"
                            .formatted(type, "ENUM_SET".equals(type)
                                    ? "返回的是取值集合（多行），不是单个数值"
                                    : "比的是元数据（列清单），不发聚合查询"));
            default -> throw new IllegalArgumentException(
                    "不支持的指标类型：" + type);
        };
    }

    /**
     * 取列引用（名字 + 类型）。
     *
     * <p>类型不是可有可无的：ES 的 {@code text} 字段被分词，直接拿它做聚合
     * 会**静默返回错的结果**，必须换成 {@code .keyword}。而"是不是 text"
     * 只有元数据知道，所以这里要查一次列类型。
     */
    private com.liusongboyy.guarddata.engine.check.ColumnRef columnRef(
            TryRequest req, String type, TableRow table) {
        if (req.columnName() == null || req.columnName().isBlank()) {
            throw new IllegalArgumentException(type + " 类型必须指定列");
        }
        String dataType = checkMapper.selectColumnType(table.id(), req.columnName());
        return new com.liusongboyy.guarddata.engine.check.ColumnRef(
                req.columnName(), dataType);
    }

    /**
     * ES 的表名要按索引模式解析；关系库就是物理表名。
     *
     * <p>与 {@code CheckRunService.resolveTableName} 同一套规则——
     * 试跑与正式执行必须查同一个索引，否则「试跑通过、正式失败」。
     */
    private static String resolveTableName(TableRow table, LocalDate day) {
        String kind = table.esIndexKind();
        String template = table.esIndexTemplate();
        if (kind == null || kind.isBlank() || template == null || template.isBlank()) {
            return table.tableName();
        }
        return new com.liusongboyy.guarddata.engine.datasource.EsIndexPattern(
                com.liusongboyy.guarddata.engine.datasource.EsIndexPattern.Kind.of(kind),
                template, table.esDateFormat()).resolve(day);
    }

    /**
     * 把常见错误翻译成下一步动作。
     *
     * <h2>为什么需要它</h2>
     *
     * <p>数据库的报错是给写 SQL 的人看的，而这里的用户是配置监控的人。
     * 同一个错误在两者眼里的"下一步"完全不同：
     * {@code Unknown column [SECOND]} 对 DBA 意味着"函数参数写错了"，
     * 而实际原因是**这个库根本不支持 TIMESTAMPDIFF**。
     */
    static String hintFor(String error) {
        if (error == null) {
            return null;
        }
        String e = error.toLowerCase(java.util.Locale.ROOT);
        if (e.contains("unknown function") || e.contains("unknown column [second]")
                || e.contains("unknown column [minute]") || e.contains("unknown column [hour]")
                || e.contains("unknown column [day]")) {
            return "这个数据库不支持该函数。Elasticsearch 6.8 不支持 TIMESTAMPDIFF / "
                    + "DATE_ADD / DATE_FORMAT / CASE WHEN；改用聚合函数（SUM/COUNT/AVG/"
                    + "COUNT(DISTINCT)）并配合 IFNULL 或 COALESCE";
        }
        if (e.contains("unknown column") || e.contains("did you mean")) {
            return "列名不存在。请核对列清单（区分大小写；ES 的 text 字段需要改成 "
                    + ".keyword 才能做精确匹配与聚合）";
        }
        if (e.contains("mismatched input") || e.contains("failed to parse")
                || e.contains("syntax")) {
            return "SQL 语法不被目标库接受。注意：表达式只能写**聚合片段**"
                    + "（如 SUM(amount)/COUNT(*)），不能写完整的 SELECT 语句";
        }
        if (e.contains("timeout") || e.contains("timed out")) {
            return "查询超时。可能是时间范围太大或缺少时间列过滤——"
                    + "检查所属表是否声明了时间列";
        }
        if (e.contains("index_not_found") || e.contains("no such index")) {
            return "目标索引不存在。ES 的按日期展开模式（DATED）会用业务时间算出索引名，"
                    + "日期算错就会查一个不存在的索引";
        }
        return null;
    }
}
