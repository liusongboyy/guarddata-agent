package com.liusongboyy.guarddata.service.check;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
import com.liusongboyy.guarddata.engine.check.MetricType;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.QueryExecutor;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import com.liusongboyy.guarddata.engine.detect.Baseline;
import com.liusongboyy.guarddata.engine.detect.Confidence;
import com.liusongboyy.guarddata.engine.detect.MetricEvaluator;
import com.liusongboyy.guarddata.engine.detect.MetricPoint;
import com.liusongboyy.guarddata.engine.detect.Verdict;
import com.liusongboyy.guarddata.engine.detect.VerdictStatus;
import com.liusongboyy.guarddata.engine.incident.AnomalyKind;
import com.liusongboyy.guarddata.engine.incident.AnomalySeverity;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import com.liusongboyy.guarddata.service.incident.AnomalyRow;
import com.liusongboyy.guarddata.service.incident.IncidentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/**
 * 跑一条检查：渲染 SQL → 执行 → 算基线 → 判定 → 落库。
 *
 * <h2>这个类是 M1 的出口标准</h2>
 *
 * <p>「手工触发一条检查，得到判定并能在库里看到指标点」。算法部分全在 engine
 * （纯函数、可单测、可被 CLI 重放），这里只做编排与 I/O。
 *
 * <h2>三条落库规则</h2>
 *
 * <ol>
 *   <li><strong>每次执行都写 {@code gd_check_run}</strong>，包括 ERROR / OBSERVING /
 *       SKIP_RECORD_ONLY。理由：这三种在指标点表里和"没跑过"长得一样（都没有行），
 *       而"检查静默失效"与"数据健康"必须能分开</li>
 *   <li><strong>只有 {@code producesMetricPoint()} 为真的状态写 {@code gd_metric_point}</strong>。
 *       ERROR 写 0 会让基线里混进 0，之后所有 z 值都失真</li>
 *   <li><strong>两者都用 ON DUPLICATE KEY UPDATE</strong>：唯一键是
 *       {@code (check_id, ts)}，补跑必须覆盖而不是追加</li>
 * </ol>
 *
 * <h2>失败要分级</h2>
 *
 * <p>执行失败（连不上、SQL 错）是 {@code ERROR} 判定，正常落库并返回；
 * 配置错误（JSON 不合法、类型不支持）抛 {@link BusinessException}——
 * 后者是"人配错了"，重试没有意义，必须让人去改。
 */
@Service
public class CheckRunService {

    private static final Logger log = LoggerFactory.getLogger(CheckRunService.class);

    private final CheckMapper checkMapper;
    private final TableMapper tableMapper;
    private final DatasourceMapper datasourceMapper;
    private final MetricPointMapper pointMapper;
    private final CheckSpecParser parser;
    private final QueryExecutor executor;
    private final ObjectMapper json;
    private final IncidentService incidentService;
    private final SchemaChangeService schemaChange;
    private final EnumSetMapper enumSets;

    public CheckRunService(CheckMapper checkMapper, TableMapper tableMapper,
                           DatasourceMapper datasourceMapper, MetricPointMapper pointMapper,
                           CheckSpecParser parser, @org.springframework.beans.factory.annotation.Qualifier("engineQueryExecutor")
            QueryExecutor executor, ObjectMapper json,
                           IncidentService incidentService,
                           SchemaChangeService schemaChange,
                           EnumSetMapper enumSets) {
        this.checkMapper = checkMapper;
        this.tableMapper = tableMapper;
        this.datasourceMapper = datasourceMapper;
        this.pointMapper = pointMapper;
        this.parser = parser;
        this.executor = executor;
        this.json = json;
        this.incidentService = incidentService;
        this.schemaChange = schemaChange;
        this.enumSets = enumSets;
    }

    /**
     * 一次执行的结果，直接给接口返回。
     *
     * @param runId       执行记录 id
     * @param status      判定状态
     * @param value       采集值；执行失败时为 null
     * @param baselineDesc 基线的一行说明（"中心 100 ± 2（8 个历史点）"）
     * @param triggeredBy 触发依据
     * @param sql         实际执行的 SQL（仅审计展示）
     */
    public record RunResult(
            long runId,
            long checkId,
            LocalDateTime ts,
            String status,
            Double value,
            String baselineDesc,
            String triggeredBy,
            String sql,
            boolean metricPointWritten,
            Long anomalyId
    ) {
    }

    /**
     * 手工触发一条检查。
     *
     * @param checkId   检查 id
     * @param targetDay 业务时间（被检查的那一天）；null 表示昨天
     */
    @Transactional
    public RunResult runOnce(long checkId, LocalDate targetDay) {
        CheckRow check = checkMapper.selectById(checkId);
        if (check == null) {
            throw new BusinessException(40400, "检查不存在：id=" + checkId);
        }
        if (!check.enabled()) {
            throw new BusinessException(40902, "检查「" + check.name() + "」已停用，不能执行");
        }

        TableRow table = tableMapper.selectById(check.tableId());
        if (table == null) {
            throw new BusinessException(40400, "检查所属的表不存在：tableId=" + check.tableId());
        }
        if (!table.enabled()) {
            throw new BusinessException(40902, "该检查所属的表已停用监控，不能执行");
        }

        // 业务时间：显式给了就用它；没给就按检查自己的 **windowOffset** 算。
        //
        // **原来硬编码 minusDays(1)。** 那让"检查哪一天的数据"这个配置
        // 变成一个改了也不生效的摆设——用户在界面上选了"前一周"，
        // 实际仍只查昨天，而界面上看不出任何异常。
        LocalDate day = targetDay != null ? targetDay : scheduledBusinessDate(check);
        LocalDateTime ts = day.atStartOfDay();

        CheckSpecParser.Parsed spec = parser.parse(check,
                table.snapshot() ? null : table.timeColumn());

        long startedAtMs = System.currentTimeMillis();
        LocalDateTime startedAt = LocalDateTime.now();

        // **结构变更不走 SQL 渲染。**
        //
        // 它比的是列清单本身，没有聚合查询可跑。放在这里分流而不是
        // 在 render() 里返回一条假 SQL：后者会让执行记录里出现一句
        // 从没执行过的 SQL，而那比"没有 SQL"更容易误导人。
        if (spec.metricType() == com.liusongboyy.guarddata.engine.check.MetricType.SCHEMA_CHANGE) {
            return runSchemaChange(check, table, ts, startedAt, startedAtMs);
        }
        // **枚举值集合同理**：结果是多行（每个取值一行）而不是一个标量，
        // 判定方式与数值基线完全不同——比的是集合本身
        if (spec.metricType() == com.liusongboyy.guarddata.engine.check.MetricType.ENUM_SET) {
            return runEnumSet(check, table, spec, ts, day, startedAt, startedAtMs);
        }

        // ---- 渲染 + 执行 ----
        String datasourceType = datasourceMapper.selectById(table.datasourceId()) == null
                ? null
                : datasourceMapper.selectById(table.datasourceId()).dbType();
        if (datasourceType == null) {
            throw new BusinessException(40400,
                    "检查所属表的数据源不存在：datasourceId=" + table.datasourceId());
        }

        MetricSqlRenderer renderer = new MetricSqlRenderer(SqlDialects.of(datasourceType));
        RenderedSql sql;
        try {
            sql = render(spec, renderer, table, day);
        } catch (IllegalArgumentException e) {
            // 配置与表结构不一致（如无时间列却要算延迟）
            throw new BusinessException(40001,
                    "检查「%s」无法渲染 SQL：%s".formatted(check.name(), e.getMessage()));
        }

        String executedSql = sql.displaySql();
        Double currentValue = null;
        String failure = null;
        long scannedRows = 0;

        try {
            SqlExecutor.Execution exec = executor.execute(String.valueOf(table.datasourceId()), sql);
            scannedRows = exec.result().rowCount();
            currentValue = exec.result().scalar();
            if (currentValue == null && spec.metricType().hasNumericBaseline()) {
                // 指标查询返回 NULL：可能是没有数据，也可能是表达式写错。
                // 当 ERROR 处理——报 0 会让"数据没进来"看起来像"数据正常"
                failure = "指标查询返回 NULL（该分区可能没有数据）";
            }
        } catch (SqlExecutor.SqlExecutionException e) {
            failure = e.getMessage();
            log.warn("检查执行失败 checkId={} name={}：{}", checkId, check.name(), e.getMessage());
        }

        // ---- 环比/同比的参照期 ----
        //
        // 参照期是**业务时间**上的前一个周期，不是"上一次执行"。
        // 用上一次执行会让补跑历史分区时参照到错误的日期——
        // 而那个错法看起来像"数据突然变了"
        Double referenceValue = null;
        if (spec.detectionSpec().periodCompare() != null) {
            int offset = spec.detectionSpec().effectivePeriodOffsetDays();
            LocalDate refDay = day.minusDays(offset);
            try {
                RenderedSql refSql = renderForDay(spec, renderer, table, refDay);
                referenceValue = executor.execute(
                        String.valueOf(table.datasourceId()), refSql).result().scalar();
            } catch (RuntimeException e) {
                // 参照期查不到数据是**常见**的（新表、历史未回填）。
                // 不判定而不是判 PASS——见 VerdictEvaluator.periodCompare
                log.debug("参照期 {} 取值失败（跳过期间比较）：{}", refDay, e.getMessage());
            }
        }

        // ---- 算基线 + 判定（engine 纯函数）----
        List<MetricPoint> history = loadHistory(checkId, ts, spec);
        MetricEvaluator.Result evaluated;
        try {
            evaluated = MetricEvaluator.evaluate(new MetricEvaluator.Request(
                    currentValue, history, spec.baselineSpec(), spec.detectionSpec(),
                    false, failure, ts, referenceValue));
        } catch (RuntimeException e) {
            // 评估本身出错是程序缺陷，不是数据问题——不能吞成 ERROR 判定
            throw new IllegalStateException(
                    "检查 id=%d 的评估失败（这是程序缺陷，不是数据问题）".formatted(checkId), e);
        }

        Verdict verdict = evaluated.verdict();
        Baseline baseline = evaluated.baseline();
        long durationMs = System.currentTimeMillis() - startedAtMs;

        // ---- 落库：先 run（拿 id），再 point ----
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("checkId", checkId);
        run.put("ts", ts);
        run.put("status", verdict.status().name());
        run.put("startedAt", startedAt);
        run.put("durationMs", durationMs);
        run.put("scannedRows", scannedRows == 0 ? null : scannedRows);
        run.put("sampled", false);
        run.put("sampleRatio", null);
        run.put("executedSql", executedSql);
        run.put("score", finiteOrNull(verdict.score()));
        run.put("scoreKind", verdict.scoreKind());
        run.put("deviation", finiteOrNull(verdict.deviation()));
        run.put("triggeredBy", truncate(verdict.triggeredBy(), 500));
        run.put("confidence", verdict.confidence().name());
        run.put("baselineJson", baselineJson(baseline));
        run.put("errorMessage", failure == null ? null : truncate(failure, 1000));
        pointMapper.upsertRun(run);

        Long runId = pointMapper.findRunId(checkId, ts);
        if (runId == null) {
            // upsert 成功了却查不到：说明唯一键与查询条件不一致，是 DDL 或 Mapper 的缺陷
            throw new IllegalStateException(
                    "执行记录写入后查不到（checkId=%d ts=%s）".formatted(checkId, ts));
        }

        boolean pointWritten = verdict.status().producesMetricPoint()
                && currentValue != null;
        if (pointWritten) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("checkId", checkId);
            point.put("ts", ts);
            point.put("collectedAt", LocalDateTime.now());
            // DECIMAL 列：用 BigDecimal 传，别让 double 的 0.1 变成 0.1000000000000000055
            point.put("value", BigDecimal.valueOf(currentValue));
            point.put("rowCount", scannedRows == 0 ? null : scannedRows);
            point.put("sampled", false);
            point.put("sampleRatio", null);
            point.put("runId", runId);
            pointMapper.upsertPoint(point);
        }

        // ---- 判定需要人处理时产出异常 ----
        //
        // 三种都产：WARN / FAIL 是数据异常，ERROR 是监控失效。
        // **ERROR 也产**，而且严重度固定 HIGH 之外还要标记 monitoringFailure，
        // 因为"我们看不见数据了"比"数据看起来不对"更紧急——
        // 前者意味着所有其它检查的结果都可能已不可靠。
        //
        // OBSERVING / SKIP_RECORD_ONLY / PASS 不产：它们不是"需要人处理的事"。
        Long anomalyId = null;
        if (verdict.status().alerts()) {
            anomalyId = recordAnomaly(check, table, runId, ts, verdict, currentValue,
                    baseline, failure != null);
        }

        log.info("检查执行完成 checkId={} status={} value={} 基线={} 耗时={}ms{}",
                checkId, verdict.status(), currentValue, baseline.describe(), durationMs,
                anomalyId == null ? "" : " anomalyId=" + anomalyId);

        return new RunResult(runId, checkId, ts, verdict.status().name(), currentValue,
                baseline.describe(), verdict.triggeredBy(), executedSql, pointWritten,
                anomalyId);
    }

    /**
     * 按检查自己的执行计划算"该查哪一天"。
     *
     * <p>解析失败时回落到 -1（昨天）——那是最常见的配置，也是本产品
     * 一直以来的默认。**不因为计划配置写坏就让检查跑不了**：
     * 一条检查的 schedule 有 typo 不该让它彻底失效。
     *
     * @param check 检查
     * @return 业务日期
     */
    LocalDate scheduledBusinessDate(CheckRow check) {
        int offset = -1;
        String raw = check.scheduleJson();
        if (raw != null && !raw.isBlank()) {
            try {
                JsonNode node = json.readTree(raw);
                JsonNode off = node.path("windowOffset");
                if (off.isIntegralNumber()) {
                    offset = off.asInt();
                }
            } catch (RuntimeException e) {
                log.warn("检查 {} 的 scheduleJson 无法解析，按「昨天」处理：{}",
                        check.id(), e.getMessage());
            }
        }
        return LocalDate.now().plusDays(offset);
    }

    /**
     * 枚举值集合检查的执行。
     *
     * <h2>为什么单独一条路径</h2>
     *
     * <p>{@code enumSet} 渲染出来的 SQL 返回**多行**（每个取值一行），
     * 而数值指标都是单值。用 {@code scalar()} 取会被截成第一行——
     * 那会让"取值集合变了"永远检测不出来，而看起来一切正常。
     *
     * <h2>value 存基数，集合存另一张表</h2>
     *
     * <p>{@code gd_metric_point.value} 是 decimal，装不下集合。所以：
     * <ul>
     *   <li>{@code value} = 基数，仍可画趋势、仍可看"取值变多还是变少"</li>
     *   <li>{@code gd_enum_set_snapshot} = 集合本身，用于精确比对</li>
     * </ul>
     *
     * <p>只存基数是不够的：{@code {A,B}} → {@code {A,C}} 的基数都是 2，
     * 而那是一次真实的口径变化。
     *
     * <h2>判定不看 z 值</h2>
     *
     * <p>「新增了一个取值」没有"偏离几个 σ"可言。判定是集合的差集，
     * 严重度按"变了什么"分档（见 {@link EnumSetComparator#severityOf}）。
     */
    private RunResult runEnumSet(CheckRow check, TableRow table, CheckSpecParser.Parsed spec,
                                 LocalDateTime ts, LocalDate day,
                                 LocalDateTime startedAt, long startedAtMs) {
        String datasourceType = datasourceMapper.selectById(table.datasourceId()) == null
                ? null : datasourceMapper.selectById(table.datasourceId()).dbType();
        if (datasourceType == null) {
            throw new BusinessException(40400,
                    "检查所属表的数据源不存在：datasourceId=" + table.datasourceId());
        }
        MetricSqlRenderer renderer = new MetricSqlRenderer(SqlDialects.of(datasourceType));

        RenderedSql sql;
        try {
            String col = spec.columnName();
            if (col == null || col.isBlank()) {
                throw new IllegalArgumentException("枚举值检查必须指定列");
            }
            String colType = checkMapper.selectColumnType(table.id(), col);
            sql = renderer.enumSet(table.tableName(),
                    table.snapshot() ? null : table.timeColumn(),
                    new com.liusongboyy.guarddata.engine.check.ColumnRef(col, colType),
                    day, null);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(40001,
                    "检查「%s」无法渲染 SQL：%s".formatted(check.name(), e.getMessage()));
        }

        Set<String> current = new LinkedHashSet<>();
        String failure = null;
        long scannedRows = 0;

        try {
            SqlExecutor.Execution exec =
                    executor.execute(String.valueOf(table.datasourceId()), sql);
            scannedRows = exec.result().rowCount();
            for (List<Object> row : exec.result().rows()) {
                if (row.isEmpty() || row.get(0) == null) {
                    continue;
                }
                current.add(String.valueOf(row.get(0)));
            }
            if (current.isEmpty()) {
                // 空集合可能意味着"这一列全是 NULL"或"分区没有数据"。
                // 报成"集合变为空"会让人以为取值被清空了
                failure = "取值集合为空（该分区没有数据，或该列全是 NULL）";
            }
        } catch (SqlExecutor.SqlExecutionException e) {
            failure = e.getMessage();
            log.warn("枚举值检查执行失败 checkId={}：{}", check.id(), e.getMessage());
        }

        // 与基线比对：严格早于当期，避免自己与自己比
        EnumSetMapper.Snapshot prev = failure == null
                ? enumSets.selectLatestBefore(check.id(), ts) : null;
        Set<String> baseline = prev == null ? null
                : com.liusongboyy.guarddata.engine.check.EnumSetComparator
                    .deserialize(prev.valuesEnc());

        var cmp = com.liusongboyy.guarddata.engine.check.EnumSetComparator
                .compare(baseline, current);

        VerdictStatus status;
        String triggeredBy;
        if (failure != null) {
            status = VerdictStatus.ERROR;
            triggeredBy = failure;
        } else if (!cmp.hasBaseline()) {
            status = VerdictStatus.OBSERVING;
            triggeredBy = cmp.summarize();
        } else if (cmp.changed()) {
            status = VerdictStatus.FAIL;
            triggeredBy = cmp.summarize();
        } else {
            status = VerdictStatus.PASS;
            triggeredBy = cmp.summarize();
        }

        long durationMs = System.currentTimeMillis() - startedAtMs;
        double value = current.size();

        // 执行记录
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("checkId", check.id());
        run.put("ts", ts);
        run.put("status", status.name());
        run.put("startedAt", startedAt);
        run.put("durationMs", durationMs);
        run.put("scannedRows", scannedRows == 0 ? null : scannedRows);
        run.put("sampled", false);
        run.put("sampleRatio", null);
        run.put("executedSql", sql.displaySql());
        // score 存"变化项数"而不是 z 值：界面可以据此说"变了 2 项"
        run.put("score", (double) (cmp.added().size() + cmp.removed().size()));
        run.put("scoreKind", "count");
        run.put("deviation", null);
        run.put("triggeredBy", truncate(triggeredBy, 500));
        run.put("confidence", Confidence.HIGH.name());
        run.put("baselineJson", null);
        run.put("errorMessage", failure == null ? null : truncate(failure, 1000));
        pointMapper.upsertRun(run);

        Long runId = pointMapper.findRunId(check.id(), ts);
        if (runId == null) {
            throw new IllegalStateException(
                    "执行记录写入后查不到（checkId=%d ts=%s）".formatted(check.id(), ts));
        }

        boolean pointWritten = status.producesMetricPoint() && failure == null;
        if (pointWritten) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("checkId", check.id());
            point.put("ts", ts);
            point.put("collectedAt", LocalDateTime.now());
            point.put("value", BigDecimal.valueOf(value));
            point.put("rowCount", scannedRows == 0 ? null : scannedRows);
            point.put("sampled", false);
            point.put("sampleRatio", null);
            point.put("runId", runId);
            pointMapper.upsertPoint(point);

            // 集合快照：下一次比对靠它
            Map<String, Object> snap = new LinkedHashMap<>();
            snap.put("checkId", check.id());
            snap.put("ts", ts);
            snap.put("collectedAt", LocalDateTime.now());
            snap.put("cardinality", current.size());
            snap.put("valuesEnc", com.liusongboyy.guarddata.engine.check.EnumSetComparator
                    .serialize(current));
            snap.put("runId", runId);
            enumSets.upsert(snap);
        }

        Long anomalyId = null;
        if (status.alerts()) {
            anomalyId = recordEnumAnomaly(check, table, runId, ts, status, cmp, failure);
        }

        log.info("枚举值检查完成 checkId={} status={} 取值={} 新增={} 消失={} 耗时={}ms",
                check.id(), status, current.size(), cmp.added().size(),
                cmp.removed().size(), durationMs);

        return new RunResult(runId, check.id(), ts, status.name(), value,
                cmp.summarize(), triggeredBy, sql.displaySql(), pointWritten, anomalyId);
    }

    /** 枚举值变更的异常记录。 */
    private Long recordEnumAnomaly(CheckRow check, TableRow table, long runId,
                                   LocalDateTime ts, VerdictStatus status,
                                   com.liusongboyy.guarddata.engine.check.EnumSetComparator.Result cmp,
                                   String failure) {
        boolean monitoringFailure = status == VerdictStatus.ERROR;
        AnomalySeverity severity = monitoringFailure
                ? AnomalySeverity.HIGH
                : com.liusongboyy.guarddata.engine.check.EnumSetComparator.severityOf(cmp);
        if (severity == null) {
            severity = AnomalySeverity.MEDIUM;
        }

        AnomalyRow row = new AnomalyRow(
                0,
                check.id(),
                table.id(),
                runId,
                ts,
                LocalDateTime.now(),
                severity.name(),
                AnomalyKind.ENUM_SET_CHANGED.name(),
                monitoringFailure,
                null, null, null, null, null,
                Confidence.HIGH.name(),
                null);
        return incidentService.recordAnomaly(row);
    }

    /**
     * 结构变更检查的执行。
     *
     * <h2>它的判定不走 z 值</h2>
     *
     * <p>没有"数值偏离了几倍标准差"这回事——结构要么变了要么没变。
     * 所以这里直接构造一个 {@code FIXED} 模式下结论明确的判定，
     * 而不是绕一圈塞进数值基线。
     *
     * <h3>三种状态</h3>
     *
     * <ul>
     *   <li><b>无快照</b> → {@code OBSERVING}。不是"结构没变"，是"我们还不知道"。
     *       判 PASS 会把一件未知的事说成已知的</li>
     *   <li><b>有变更</b> → {@code FAIL}，并把变更清单落进 gd_schema_change</li>
     *   <li><b>无变更</b> → {@code PASS}</li>
     * </ul>
     *
     * <h2>不更新快照</h2>
     *
     * <p>比对完**不重写** {@code gd_table_column}。快照代表"我们认可的结构"，
     * 自动更新等于把变更悄悄接受，下次就再也报不出来。
     * 要接受新结构，应重新跑一次接入——那会重写快照，是一个显式动作。
     */
    private RunResult runSchemaChange(CheckRow check, TableRow table, LocalDateTime ts,
                                      LocalDateTime startedAt, long startedAtMs) {
        SchemaChangeService.Outcome outcome;
        String failure = null;
        try {
            outcome = schemaChange.check(table);
        } catch (RuntimeException e) {
            // 读不到元数据 = 监控失效，不是结构变了。两者必须分开：
            // 前者下一步是查连接，后者下一步是查变更
            failure = truncate("读取表结构失败：" + e.getMessage(), 1000);
            log.warn("结构变更检查失败 checkId={}：{}", check.id(), e.getMessage());
            outcome = new SchemaChangeService.Outcome(List.of(), false, 0, failure);
        }

        VerdictStatus status;
        String triggeredBy;
        if (failure != null) {
            status = VerdictStatus.ERROR;
            triggeredBy = "无法读取表结构（连接或权限问题，不是结构变更）";
        } else if (outcome.firstRun()) {
            status = VerdictStatus.OBSERVING;
            triggeredBy = "首次检测，还没有可比对的列快照——本次只记录当前结构";
        } else if (outcome.changed()) {
            status = VerdictStatus.FAIL;
            triggeredBy = outcome.summary();
        } else {
            status = VerdictStatus.PASS;
            triggeredBy = outcome.summary();
        }

        long durationMs = System.currentTimeMillis() - startedAtMs;

        // 执行记录仍然要写：结构变更检查也有"什么时候跑过、结论是什么"
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("checkId", check.id());
        run.put("ts", ts);
        run.put("status", status.name());
        run.put("startedAt", startedAt);
        run.put("durationMs", durationMs);
        run.put("scannedRows", null);
        run.put("sampled", false);
        run.put("sampleRatio", null);
        // **executed_sql 是必填列**，而结构变更没有 SQL。
        //
        // 不放宽约束（那条约束的理由是"检测必须可复现"，见 DDL 注释），
        // 而是写一句人话描述这次做了什么——它同样能回答
        // "这条结论是怎么来的"：
        //
        //   METADATA compare：gd_table_column 快照 × DatabaseMetaData 当前结构
        //
        // 留空或写 null 会触发 NOT NULL 约束；写一句假 SQL 更糟——
        // 会让人以为真有那么一条查询被跑过。
        run.put("executedSql",
                "METADATA COMPARE: 比对 gd_table_column 快照与数据源当前列清单"
                        + "（table=" + table.tableName() + "）");
        run.put("score", null);
        run.put("scoreKind", null);
        run.put("deviation", null);
        run.put("triggeredBy", truncate(triggeredBy, 500));
        run.put("confidence", Confidence.HIGH.name());
        run.put("baselineJson", null);
        run.put("errorMessage", failure == null ? null : truncate(failure, 1000));
        pointMapper.upsertRun(run);

        Long runId = pointMapper.findRunId(check.id(), ts);
        if (runId == null) {
            throw new IllegalStateException(
                    "执行记录写入后查不到（checkId=%d ts=%s）".formatted(check.id(), ts));
        }

        // 变更清单落库：界面与告警要能说清"到底变了哪一列"
        if (outcome.changed()) {
            schemaChange.persist(table.id(), outcome.changes());
        }

        Long anomalyId = null;
        if (status.alerts()) {
            anomalyId = recordSchemaAnomaly(check, table, runId, ts, status, outcome, failure);
        }

        log.info("结构变更检查完成 checkId={} status={} 变更={} 列数={} 耗时={}ms",
                check.id(), status, outcome.changes().size(), outcome.columnCount(), durationMs);

        return new RunResult(runId, check.id(), ts, status.name(), null,
                outcome.summary(), triggeredBy, null, false, anomalyId);
    }

    /** 结构变更的异常记录。与指标异常同一个表，但 {@code currentValue} 为空。 */
    private Long recordSchemaAnomaly(CheckRow check, TableRow table, long runId,
                                     LocalDateTime ts, VerdictStatus status,
                                     SchemaChangeService.Outcome outcome, String failure) {
        boolean monitoringFailure = status == VerdictStatus.ERROR;
        AnomalySeverity severity = monitoringFailure
                ? AnomalySeverity.HIGH
                // 删列/类型变化会让已有检查失效，比"加了一列"严重
                : outcome.changes().stream().anyMatch(c -> c.kind().breaksChecks())
                    ? AnomalySeverity.HIGH : AnomalySeverity.MEDIUM;

        // 结构变更没有数值：current / deviation / score 全为 null。
        // 填 0 会让界面显示"当前值 0"，而 0 在这里是一个具体数字，
        // 会被误读成"测出来是 0"
        AnomalyRow row = new AnomalyRow(
                0,
                check.id(),
                table.id(),
                runId,
                ts,
                LocalDateTime.now(),
                severity.name(),
                AnomalyKind.SCHEMA_CHANGE.name(),
                monitoringFailure,
                null, null, null, null, null,
                Confidence.HIGH.name(),
                null);
        return incidentService.recordAnomaly(row);
    }

    /**
     * 产出一条异常记录。
     *
     * <p>时间是**业务时间**（{@code ts}）而不是检测时间——与指标点同一个判据。
     * 补跑历史分区时两者相差很远，而合并用的是业务时间。
     */
    private long recordAnomaly(CheckRow check, TableRow table, long runId, LocalDateTime ts,
                               Verdict verdict, Double current, Baseline baseline,
                               boolean monitoringFailure) {
        boolean isMonitoringFailure = verdict.status()
                == com.liusongboyy.guarddata.engine.detect.VerdictStatus.ERROR;
        AnomalySeverity severity = isMonitoringFailure
                ? AnomalySeverity.HIGH
                // ERROR 之外按置信度派生——置信度已经回答了"这条告警有多可信"，
                // 再让人配一个严重度就是同一件事配两遍
                : AnomalySeverity.fromConfidence(verdict.confidence());

        AnomalyRow row = new AnomalyRow(
                0,
                check.id(),
                table.id(),
                runId,
                ts,
                LocalDateTime.now(),
                severity.name(),
                AnomalyKind.of(currentMetricType(check), verdict.deviation()).name(),
                isMonitoringFailure,
                current == null ? null : java.math.BigDecimal.valueOf(current),
                Double.isFinite(baseline.center())
                        ? java.math.BigDecimal.valueOf(baseline.center()) : null,
                Double.isFinite(verdict.deviation()) ? verdict.deviation() : null,
                Double.isFinite(verdict.score()) ? verdict.score() : null,
                verdict.scoreKind(),
                verdict.confidence().name(),
                null);
        return incidentService.recordAnomaly(row);
    }

    /** 从 metric_json 里取 type，用于异常分类。解析失败时归到业务指标偏离。 */
    private String currentMetricType(CheckRow check) {
        try {
            return json.readTree(check.metricJson()).path("type").asText("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    /**
     * 取历史指标点。
     *
     * <p>只取同类采样状态的点由 engine 的 {@code filterHistory} 做——
     * 这里把全部历史给它，让过滤规则只有一处。
     */
    private List<MetricPoint> loadHistory(long checkId, LocalDateTime before,
                                          CheckSpecParser.Parsed spec) {
        List<MetricPointMapper.MetricPointRow> rows = pointMapper.selectHistory(checkId, before);
        List<MetricPoint> out = new ArrayList<>(rows.size());
        for (MetricPointMapper.MetricPointRow r : rows) {
            Double ratio = r.sampleRatio() == null ? null : r.sampleRatio().doubleValue();
            out.add(new MetricPoint(r.value().doubleValue(), r.ts(), r.sampled(), ratio));
        }
        return out;
    }

    /**
     * 渲染指定业务日期的 SQL。
     *
     * <p>与 {@link #render} 同一份逻辑，只是日期不同——环比/同比要按参照日
     * 再渲染一次。抽出来而不是复制一份：两处的参数顺序一旦不一致，
     * 表现是"参照期查了错的日子"，而那个错法不会报错。
     */
    private RenderedSql renderForDay(CheckSpecParser.Parsed spec, MetricSqlRenderer renderer,
                                     TableRow table, LocalDate day) {
        return render(spec, renderer, table, day);
    }

    private RenderedSql render(CheckSpecParser.Parsed spec, MetricSqlRenderer renderer,
                               TableRow table, LocalDate day) {
        String timeColumn = spec.timeColumn();
        // **ES 的表名要按索引模式解析。**
        //
        // ES 的"表"是一串按时间滚动的索引。通配符模式下原样使用
        // （靠时间列过滤裁剪），日期展开模式下按 day 算出具体索引名。
        // 关系库的 tableName() 就是物理表名，不受影响（三个 esIndex* 都是 null）
        String tableRef = resolveTableName(table, day);
        return switch (spec.metricType()) {
            case ROW_COUNT -> renderer.rowCount(tableRef, timeColumn, day, null);
            // ES 的 text 字段要被替换成 .keyword（见 ColumnRef 与方言的说明）。
            // 关系库的 mapping 为 null，行为不变
            case NULL_RATE -> renderer.nullRate(tableRef,
                    timeColumn, columnRef(spec, table), day, null);
            case DISTINCT_COUNT -> renderer.distinctCount(tableRef,
                    timeColumn, columnRef(spec, table), day, null);
            case FRESHNESS -> renderer.freshnessSeconds(tableRef, table.schemaName(),
                    timeColumn, day);
            // 人写的 SQL 表达式（ADR-0005）。四道闸门在保存前由
            // MetricExpressionValidator 校验，这里只负责渲染。
            //
            // **保存前必须校验过**：渲染器不做校验，因为它是纯字符串拼接，
            // 而校验需要表名/时间列/列清单这些上下文。
            case EXPRESSION -> renderer.expression(tableRef, timeColumn,
                    spec.expression(), spec.filter(), day, null);
            // **SCHEMA_CHANGE 不该走到这里**：它在 runOnce 开头就分流了
            // （比的是元数据，没有 SQL 可渲染）。走到这里说明分流逻辑坏了，
            // 显式报错而不是返回一条假 SQL。
            case SCHEMA_CHANGE -> throw new IllegalStateException(
                    "SCHEMA_CHANGE 应该走 runSchemaChange 分支（检查「%s」）"
                            .formatted(spec.check().name()));
            // **ENUM_SET 也不该走到这里**：它在 runOnce 开头分流了
            // （结果是多行，不是标量）。走到这里说明分流逻辑坏了
            case ENUM_SET -> throw new IllegalStateException(
                    "ENUM_SET 应该走 runEnumSet 分支（检查「%s」）"
                            .formatted(spec.check().name()));
        };
    }

    /**
     * 算出这次检查要查哪个索引/表。
     *
     * <h2>ES 的两条路</h2>
     *
     * <ul>
     *   <li>{@code WILDCARD}：原样用通配符（如 {@code sk_traffic_pos_day_*}）。
     *       ES 会按索引名里的日期做索引级裁剪，配合时间列过滤只扫命中的分片。
     *       <b>优先用这条</b>——它不怕日期算错</li>
     *   <li>{@code DATED}：按目标业务时间展开成具体索引
     *       （{@code yyyyMMdd} / {@code yyyyww} …）。
     *       用于索引内没有时间列的场合（实测本集群的 weekly 索引就是这样）</li>
     * </ul>
     *
     * <p>关系库三个字段都是 null，直接返回物理表名。
     */
    static String resolveTableName(TableRow table, LocalDate day) {
        String kind = table.esIndexKind();
        String template = table.esIndexTemplate();
        if (kind == null || kind.isBlank() || template == null || template.isBlank()) {
            return table.tableName();
        }
        try {
            return new com.liusongboyy.guarddata.engine.datasource.EsIndexPattern(
                    com.liusongboyy.guarddata.engine.datasource.EsIndexPattern.Kind.of(kind),
                    template, table.esDateFormat())
                    .resolve(day);
        } catch (RuntimeException e) {
            // 索引模式配错时**抛而不是回落到物理表名**：
            // 回落会查一个叫 sk_traffic_pos_day_* 的字面索引（不存在），
            // 返回 0 行且不报错——那是最难查的失败形态
            throw new IllegalArgumentException(
                    "表的 ES 索引模式配置有误（kind=%s, template=%s, format=%s）：%s"
                            .formatted(kind, template, table.esDateFormat(), e.getMessage()), e);
        }
    }

    /**
     * 取这一列的引用（名字 + 类型）。
     *
     * <p>类型从 {@code gd_table_column.data_type} 读——那是接入时存的快照。
     * **不在执行时去查 ES 元数据**：检查是高频操作，而 DESCRIBE 是额外的
     * 一次集群往返；而且元数据快照本来就是本产品的既有设计
     * （结构变更检测靠它）。
     *
     * <p>对 ES，{@code data_type} 存的是 REST 层的 mapping（{@code text} /
     * {@code keyword} / …），渲染器据此决定是否改用 {@code .keyword}。
     * 关系库存的是 {@code varchar(50)} 这类，渲染器不会误判。
     */
    private com.liusongboyy.guarddata.engine.check.ColumnRef columnRef(
            CheckSpecParser.Parsed spec, TableRow table) {
        String name = requireColumn(spec);
        String type = checkMapper.selectColumnType(table.id(), name);
        return new com.liusongboyy.guarddata.engine.check.ColumnRef(name, type);
    }

    private static String requireColumn(CheckSpecParser.Parsed spec) {
        if (spec.columnName() == null || spec.columnName().isBlank()) {
            throw new IllegalArgumentException(
                    "指标类型 " + spec.metricType() + " 必须指定 column_name");
        }
        return spec.columnName();
    }

    private String baselineJson(Baseline b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", b.mode().name());
        m.put("center", finiteOrNull(b.center()));
        m.put("sigma", finiteOrNull(b.sigma()));
        m.put("historySize", b.historySize());
        m.put("bucketed", b.bucketed());
        m.put("bucketKey", b.bucketKey());
        m.put("confidence", b.confidence().name());
        m.put("toleranceApplied", b.toleranceApplied());
        m.put("note", b.note());
        try {
            return json.writeValueAsString(m);
        } catch (Exception e) {
            // 序列化失败不该让整次执行失败：baseline_json 是增强信息
            log.warn("基线 JSON 序列化失败", e);
            return null;
        }
    }

    /** NaN / Infinity 不能进 JDBC 的 DOUBLE 列（MySQL 会拒），统一映射为 null。 */
    private static Double finiteOrNull(double v) {
        return Double.isFinite(v) ? v : null;
    }

    private static String truncate(String v, int max) {
        if (v == null) {
            return null;
        }
        return v.length() <= max ? v : v.substring(0, max - 1) + "…";
    }
}
