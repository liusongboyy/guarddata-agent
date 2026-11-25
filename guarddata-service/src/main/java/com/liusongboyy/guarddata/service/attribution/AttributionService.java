package com.liusongboyy.guarddata.service.attribution;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.attribution.Adtributor;
import com.liusongboyy.guarddata.engine.hypothesis.HypothesisWriter;
import com.liusongboyy.guarddata.engine.hypothesis.NumberWhitelist;
import com.liusongboyy.guarddata.engine.attribution.AttributionEngine;
import com.liusongboyy.guarddata.engine.attribution.Selection;
import com.liusongboyy.guarddata.engine.attribution.AttributionPlan;
import com.liusongboyy.guarddata.engine.attribution.AttributionResult;
import com.liusongboyy.guarddata.engine.attribution.AttributionStatus;
import com.liusongboyy.guarddata.engine.attribution.Finding;
import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
import com.liusongboyy.guarddata.engine.datasource.QueryResult;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.QueryExecutor;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialects;
import com.liusongboyy.guarddata.engine.incident.AnomalyKind;
import com.liusongboyy.guarddata.service.check.CheckMapper;
import com.liusongboyy.guarddata.service.check.CheckRow;
import com.liusongboyy.guarddata.service.check.TableMapper;
import com.liusongboyy.guarddata.service.check.TableRow;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import com.liusongboyy.guarddata.service.incident.AnomalyRow;
import com.liusongboyy.guarddata.service.incident.IncidentMapper;
import com.liusongboyy.guarddata.service.incident.IncidentRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 归因的取数与落库。**算结论在 engine，这里只做 I/O。**
 *
 * <h2>为什么这样切</h2>
 *
 * <p>{@link AttributionEngine} 是纯函数：输入是 {@link AttributionPlan} +
 * 维度分布，输出是结论。这样 M5 的历史回放能直接复用它——
 * 拿一段历史指标点、换个阈值、重算归因，看结论变不变。
 *
 * <p>如果取数与计算混在一起，那个能力就不存在了。
 *
 * <h2>取数的三条约束</h2>
 *
 * <ol>
 *   <li><b>基期是同一星期几的上一周</b>，不是"昨天"。</li>
 *   <li><b>维度下钻只查已确认的候选</b>（{@code dimension_selected = 1}），
 *       且基数在 2–50 之间。基数 100 万的 {@code user_id} 会让每个取值
 *       都"贡献很小"，等于没归因</li>
 *   <li><b>预算</b>：最多 5 个维度 × 2 条 SQL。超出即返回 PARTIAL——
 *       归因是增强，不能让它拖住告警</li>
 * </ol>
 */
@Service
public class AttributionService implements com.liusongboyy.guarddata.service.incident.AttributionTrigger {

    private static final Logger log = LoggerFactory.getLogger(AttributionService.class);

    /** 归因预算（issue 04）。 */
    static final int MAX_DIMENSIONS = 5;

    private final IncidentMapper incidentMapper;
    private final AttributionMapper mapper;
    private final TableMapper tableMapper;
    private final CheckMapper checkMapper;
    private final DatasourceMapper datasourceMapper;
    private final QueryExecutor executor;
    private final com.liusongboyy.guarddata.service.check.MetricPointMapper points;
    /**
     * 写假设用的模型。**可为 null**（未配置模型时）。
     *
     * <p>用 ObjectProvider 注入而不是直接依赖——本模块不该因为
     * "没配模型"就起不来，那是本地开发的常态。
     */
    private final org.springframework.beans.factory.ObjectProvider<
            com.liusongboyy.guarddata.engine.hypothesis.HypothesisSource> hypothesisSource;

    public AttributionService(IncidentMapper incidentMapper, AttributionMapper mapper,
                              TableMapper tableMapper, CheckMapper checkMapper,
                              DatasourceMapper datasourceMapper, @org.springframework.beans.factory.annotation.Qualifier("engineQueryExecutor")
            QueryExecutor executor,
                              com.liusongboyy.guarddata.service.check.MetricPointMapper points,
                              org.springframework.beans.factory.ObjectProvider<
                                      com.liusongboyy.guarddata.engine.hypothesis.HypothesisSource>
                                      hypothesisSource) {
        this.incidentMapper = incidentMapper;
        this.mapper = mapper;
        this.tableMapper = tableMapper;
        this.checkMapper = checkMapper;
        this.datasourceMapper = datasourceMapper;
        this.executor = executor;
        this.points = points;
        this.hypothesisSource = hypothesisSource;
    }

    /**
     * 归因一个事件。
     *
     * <p>幂等：同一事件重复归因会覆盖上一条（唯一键 {@code anomaly_id}）。
     * 归因是"给定这些事实算出结论"，重跑得到同一个结论——
     * 追加记录只会让"归因了几次"变成噪音。
     *
     * @param incidentId 事件 id
     */
    @Override
    public void attribute(long incidentId) {
        doAttribute(incidentId);
    }

    /** 归因并返回落库结果。 */
    public AttributionRow doAttribute(long incidentId) {
        IncidentRow incident = incidentMapper.selectIncident(incidentId);
        if (incident == null) {
            throw new BusinessException(40400, "事件不存在：id=" + incidentId);
        }
        List<AnomalyRow> anomalies = incidentMapper.selectByIncident(incidentId);
        if (anomalies.isEmpty()) {
            throw new BusinessException(40903, "该事件下没有异常记录，无法归因");
        }

        long started = System.currentTimeMillis();
        AnomalyRow primary = anomalies.get(0);
        TableRow table = tableMapper.selectById(primary.tableId());
        if (table == null) {
            throw new BusinessException(40400, "异常所属的表不存在：tableId=" + primary.tableId());
        }
        CheckRow check = checkMapper.selectById(primary.checkId());

        String datasourceType = datasourceMapper.selectById(table.datasourceId()) == null
                ? null : datasourceMapper.selectById(table.datasourceId()).dbType();
        if (datasourceType == null) {
            throw new BusinessException(40400, "表所属的数据源不存在");
        }
        MetricSqlRenderer renderer = new MetricSqlRenderer(SqlDialects.of(datasourceType));

        // ---- 组装 plan ----
        List<AttributionPlan.L1Signal> l1 = loadL1Signals(primary, table, check);
        List<AttributionPlan.DimensionRef> dims = loadDimensions(table);
        AttributionPlan plan = new AttributionPlan(
                new AttributionPlan.AnomalyRef(
                        primary.kind(),
                        metricTypeOf(check),
                        primary.checkId() == (check == null ? -1 : check.id())
                                ? check.columnName() : null,
                        primary.deviation() == null ? 0.0 : primary.deviation()),
                dims, l1, MAX_DIMENSIONS, 2);

        // ---- 取维度分布（这是唯一会真的打业务库的部分）----
        List<AttributionPlan.DimensionSlices> slices = new ArrayList<>();
        String fetchFailure = null;
        try {
            LocalDate day = primary.ts().toLocalDate();
            // 基期是**同一星期几的上一周**：周日与周六的行数天然不同，
            // 拿"昨天"当基期会让每个周一都变成异常
            LocalDate baselineDay = day.minusWeeks(1);
            for (AttributionPlan.DimensionRef d : dims) {
                if (slices.size() >= MAX_DIMENSIONS) {
                    break;
                }
                try {
                    Map<String, Double> base = distribution(
                            table.datasourceId(), renderer, table, d.column(), baselineDay);
                    Map<String, Double> curr = distribution(
                            table.datasourceId(), renderer, table, d.column(), day);
                    slices.add(new AttributionPlan.DimensionSlices(d.column(), base, curr));
                } catch (RuntimeException e) {
                    // 单个维度取数失败不能拖垮整个归因：剩下的维度继续，
                    // 最终状态由 engine 判为 PARTIAL
                    log.warn("维度 {} 取数失败（继续其它维度）：{}", d.column(), e.getMessage());
                    fetchFailure = "维度「%s」取数失败：%s"
                            .formatted(d.column(), firstLine(e.getMessage()));
                }
            }
        } catch (RuntimeException e) {
            fetchFailure = firstLine(e.getMessage());
            log.warn("归因取数失败 incidentId={}：{}", incidentId, e.getMessage());
        }

        // ---- L3 的两块输入（可选，取不到不影响 L1/L2）----
        com.liusongboyy.guarddata.engine.attribution.CrossDrill.Input crossDrill = null;
        List<com.liusongboyy.guarddata.engine.attribution.OnsetFinder.Point> onsetSeries = null;

        try {
            crossDrill = buildCrossDrill(primary, check, table, renderer, dims, slices);
        } catch (RuntimeException e) {
            // 交叉下钻失败不该拖垮已有结论：L1/L2 的 findings 仍然有效
            log.warn("交叉下钻取数失败 incidentId={}：{}", incidentId, firstLine(e.getMessage()));
        }
        try {
            onsetSeries = loadOnsetSeries(primary);
        } catch (RuntimeException e) {
            log.warn("起始时间定位取数失败 incidentId={}：{}", incidentId,
                    firstLine(e.getMessage()));
        }

        // ---- 算结论 ----
        AttributionResult result;
        if (fetchFailure != null && slices.isEmpty() && !dims.isEmpty()) {
            // 有维度但一条都没取到：这是"坏了"，不是"不适用"
            result = AttributionResult.failed("归因取数失败：" + fetchFailure);
        } else {
            result = AttributionEngine.attribute(plan, slices, crossDrill, onsetSeries);
        }

        // ---- M4：生成假设 ----
        //
        // **失败绝不拖垮归因。** 归因的确定性部分（findings）已经算完，
        // 缺的只是措辞。让整次归因失败等于因为"写得不好"而丢掉结论。
        HypothesisWriter.Result hypotheses;
        try {
            hypotheses = writeHypotheses(result.findings(), table, check, plan, primary);
        } catch (RuntimeException e) {
            log.warn("假设生成失败 incidentId={}（不影响 findings）：{}",
                    incidentId, firstLine(e.getMessage()));
            hypotheses = new HypothesisWriter.Result(List.of(), List.of(), false,
                    NumberWhitelist.deterministicSummary(result.findings()));
        }

        // ---- 落库 ----
        long duration = System.currentTimeMillis() - started;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("incidentId", incidentId);
        params.put("anomalyId", primary.id());
        params.put("status", result.status().name());
        params.put("stopReason", truncate(result.stopReason(), 64));
        params.put("findingsJson", findingsJson(result));
        params.put("hypothesesJson", hypothesesJson(hypotheses));
        params.put("modelKey", hypotheses.modelUsed() ? "configured" : null);
        params.put("planJson", planJson(plan, dims, slices));
        params.put("durationMs", duration);
        mapper.insert(params);

        log.info("归因完成 incidentId={} status={} findings={} 维度={} 耗时={}ms",
                incidentId, result.status(), result.findings().size(),
                result.dimensionsTried(), duration);

        return AttributionRow.from(mapper.selectByIncident(incidentId));
    }

    /**
     * 读已缓存的归因结果。
     *
     * @return 没有归因过时 null（调用方据此区分"还没归因"与"事件不存在"）
     */
    public AttributionRow latest(long incidentId) {
        AttributionMapper.AttributionRow row = mapper.selectByIncident(incidentId);
        return row == null ? null : AttributionRow.from(row);
    }

    /**
     * 取 L1 对照信号：**同表同期其它检查**的异常，外加当前异常自身。
     *
     * <h2>当前异常自身必须放进 signals</h2>
     *
     * <p>L1 的分析逻辑是"拿行数的偏离与当前指标的偏离比"。所以"当前指标"
     * 这一条必须有——但它在 signals 里**是作为对照被打量的对象**，
     * 不是作为"行数"。两者在 {@link AttributionEngine} 里按 metricType 区分。
     *
     * <h2>当前异常本身就是行数时怎么办</h2>
     *
     * <p>此时"同行数"与"当前指标"是同一条，L1 的同幅判定会恒成立，
     * 结论永远是"数据没进来"——这是个陷阱：行数异常确实常常意味着
     * 数据没进来，但也不该因此跳过维度下钻。
     * 所以那种情形下 L1 **不产"数据没进来"的结论**（没东西可对照），
     * 由 {@code AttributionEngine} 的 dataMissing 判定自然跳过。
     */
    private List<AttributionPlan.L1Signal> loadL1Signals(AnomalyRow primary, TableRow table,
                                                         CheckRow primaryCheck) {
        // 同一业务时间 ±1 天：L1 比的是"同一个数据时间上别的指标怎么了"
        java.time.LocalDateTime from = primary.ts().minusDays(1);
        java.time.LocalDateTime to = primary.ts().plusDays(1);
        List<Map<String, Object>> peers = mapper.selectPeerAnomalies(
                table.id(), primary.id(), from, to);

        List<AttributionPlan.L1Signal> out = new ArrayList<>();

        // 先放**peer**（其它检查），再放自身。
        // 顺序重要：引擎先找"行数"，如果自身就是行数会被先命中——
        // 所以自身放在最后，且引擎侧用 metricType 区分，
        // 只有**存在另一条**行数信号时"同幅"判定才有意义
        for (Map<String, Object> peer : peers) {
            Long checkId = ((Number) peer.get("checkId")).longValue();
            CheckRow c = checkMapper.selectById(checkId);
            Object dev = peer.get("deviation");
            out.add(new AttributionPlan.L1Signal(
                    metricTypeOf(c),
                    c == null ? null : c.columnName(),
                    dev == null ? 0.0 : ((Number) dev).doubleValue(),
                    true));
        }

        out.add(new AttributionPlan.L1Signal(
                metricTypeOf(primaryCheck),
                primaryCheck == null ? null : primaryCheck.columnName(),
                primary.deviation() == null ? 0.0 : primary.deviation(),
                true));
        return out;
    }

    private List<AttributionPlan.DimensionRef> loadDimensions(TableRow table) {
        return mapper.selectDimensions(table.id()).stream()
                .map(m -> new AttributionPlan.DimensionRef(
                        String.valueOf(m.get("columnName")),
                        ((Number) m.get("cardinality")).longValue()))
                .toList();
    }

    /**
     * 生成假设。
     *
     * <p>三道闸门在 engine 里（{@link com.liusongboyy.guarddata.engine.hypothesis.HypothesisWriter}），
     * 这里只负责拼提示与提取上下文。
     */
    private HypothesisWriter.Result writeHypotheses(
            List<com.liusongboyy.guarddata.engine.attribution.Finding> findings,
            TableRow table, CheckRow check,
            com.liusongboyy.guarddata.engine.attribution.AttributionPlan plan,
            AnomalyRow primary) {

        if (findings.isEmpty()) {
            return new HypothesisWriter.Result(List.of(), List.of(), false, null);
        }

        // 可操作性校验的具体对象：表名、列名、维度名、时间窗
        String day = primary.ts().toLocalDate().toString();
        List<String> timeWindow = List.of(day,
                day.substring(5),                                   // 11-24
                primary.ts().toLocalDate().minusDays(1).toString());

        var ctx = com.liusongboyy.guarddata.engine.hypothesis.ActionabilityChecker.Context
                .of(table.tableName(), table.label(), check == null ? null : check.name(),
                        check == null ? null : check.columnName(), plan, timeWindow);

        String prompt = buildHypothesisPrompt(findings, primary, table, check);

        var source = hypothesisSource.getIfAvailable();
        if (source == null) {
            // **这条日志很重要**：降级与"模型调了但没产出"在界面上长得一样
            // （都是 modelUsed=false），而排查方向完全不同——
            // 一个去查配置，一个去查模型连接
            log.info("假设生成：未装配模型，走降级");
        }
        var r = HypothesisWriter.write(source, findings, ctx, prompt);
        if (source != null && !r.modelUsed()) {
            log.warn("假设生成：模型已装配但没有产出可用内容。原因：{}",
                    HypothesisWriter.lastModelError() == null
                            ? "模型返回空文本" : HypothesisWriter.lastModelError());
        }
        if (r.modelUsed()) {
            log.info("假设生成完成：{} 条通过，{} 条被拒", r.hypotheses().size(), r.rejected().size());
        }
        return r;
    }

    /**
     * 拼提示。
     *
     * <p><b>只给 findings，不给原始数据。</b>看了几十行原始数字，模型会开始
     * "自己发现规律"——而那些规律既没算过、也进不了审计。
     * 这是 ADR-0002 在提示层的落地。
     */
    private static String buildHypothesisPrompt(
            List<com.liusongboyy.guarddata.engine.attribution.Finding> findings,
            AnomalyRow primary, TableRow table, CheckRow check) {

        StringBuilder sb = new StringBuilder();
        sb.append("你是数据质量分析师。下面是一次异常归因的**全部已知事实**。\n");
        sb.append("请给出 1–3 条可能原因，每条一行，并各附一句可执行的排查方向。\n\n");
        sb.append("硬性要求：\n");
        sb.append("1. **只能使用下面事实里出现过的数字**，不要自己算、不要估算。\n");
        sb.append("2. 排查方向必须指向具体的表名、列名、维度取值或日期，"
                + "不要写「加强监控」这类空话。\n");
        sb.append("3. 证据不足以判断时，直接写「证据不足」，不要编一个像样的理由。\n\n");

        sb.append("异常：").append(primary.kind())
                .append("，表 ").append(table.tableName());
        if (check != null) {
            sb.append("，检查「").append(check.name()).append("」");
        }
        sb.append("，业务时间 ").append(primary.ts().toLocalDate()).append("\n\n");

        sb.append("已知事实：\n");
        for (var f : findings) {
            sb.append("- [").append(f.layer()).append("] ").append(f.statement());
            if (!f.evidence().isEmpty()) {
                sb.append("（");
                sb.append(f.evidence().entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(java.util.stream.Collectors.joining(", ")));
                sb.append("）");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    /**
     * 假设落库。**被拒的也存**——排查"为什么没有假设"时需要看到它。
     *
     * <p>与 {@link #findingsJson} 同样手写：结构固定，而手写能保证
     * 无论内容里有什么字符都不会让整次归因因为序列化失败而丢掉。
     */
    private String hypothesesJson(HypothesisWriter.Result r) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"modelUsed\":").append(r.modelUsed()).append(',');
        sb.append("\"items\":[");

        boolean first = true;
        for (var h : r.hypotheses()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"text\":\"").append(escape(h.text())).append("\",")
                    .append("\"tier\":\"").append(h.tier().name()).append("\",")
                    .append("\"tierLabel\":\"").append(escape(h.tierLabel())).append("\"}");
        }
        for (var h : r.rejected()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"text\":\"").append(escape(h.text())).append("\",")
                    .append("\"rejectedReason\":\"")
                    .append(escape(h.rejectedReason())).append("\"}");
        }
        sb.append(']');

        if (r.fallbackText() != null) {
            sb.append(",\"fallbackText\":\"").append(escape(r.fallbackText())).append('"');
        }
        if (r.emptyReason() != null) {
            sb.append(",\"emptyReason\":\"").append(escape(r.emptyReason())).append('"');
        }
        sb.append('}');
        return sb.toString();
    }

    /**
     * 组装交叉下钻的输入。
     *
     * <h2>为什么要有它</h2>
     *
     * <p>L2 说「华东 解释了 82%」，而处置的人下一步一定问「华东的什么？」。
     * 不回答这个，归因就停在了一个**人还要再查一步**的位置——
     * 而那一步完全可以自动做。
     *
     * <h2>怎么做</h2>
     *
     * <p>取 L2 **最优维度**选出的首个切片，在它内部按**第二个维度**再跑
     * 两期分布。两个关键约束：
     *
     * <ul>
     *   <li>只用 L2 真正选出切片的那个维度（没有选中切片就没有可交叉的对象）</li>
     *   <li>子维度排除父维度本身，优先基数小的（基数大拆完样本不足）</li>
     * </ul>
     *
     * @return 无法交叉时返回 null，让 engine 跳过 L3（而不是造一个空输入）
     */
    private com.liusongboyy.guarddata.engine.attribution.CrossDrill.Input buildCrossDrill(
            AnomalyRow primary, CheckRow check, TableRow table, MetricSqlRenderer renderer,
            List<AttributionPlan.DimensionRef> dims,
            List<AttributionPlan.DimensionSlices> slices) {

        if (slices.isEmpty()) {
            return null;
        }

        // 找 L2 真正选出切片的那一个维度（explained 的）
        AttributionPlan.DimensionSlices best = null;
        for (AttributionPlan.DimensionSlices slice : slices) {
            Selection sel = Adtributor.select(slice.base(), slice.current(),
                    Adtributor.DEFAULT_THRESHOLD);
            if (sel.explained() && !sel.values().isEmpty()) {
                best = slice;
                break;
            }
        }
        if (best == null) {
            return null;   // L2 没选出具体切片，无可交叉
        }

        // 重新算一次拿选中的取值集合
        Selection sel = Adtributor.select(best.base(), best.current(),
                Adtributor.DEFAULT_THRESHOLD);
        List<String> parentValues = sel.values().stream()
                .map(com.liusongboyy.guarddata.engine.attribution.AttributedValue::value)
                .toList();
        if (parentValues.isEmpty()) {
            return null;
        }

        var child = com.liusongboyy.guarddata.engine.attribution.CrossDrill
                .pickChild(best.dimension(), dims);
        if (child.isEmpty()) {
            return null;
        }

        LocalDate day = primary.ts().toLocalDate();
        LocalDate baselineDay = day.minusWeeks(1);

        // 父切片内部的分布：按 child 维度 GROUP BY，但**限定在 parentValues 内**
        Map<String, Double> base = distributionWithin(table.datasourceId(), renderer, table,
                best.dimension(), parentValues, child.get().column(), baselineDay);
        Map<String, Double> curr = distributionWithin(table.datasourceId(), renderer, table,
                best.dimension(), parentValues, child.get().column(), day);

        double parentBaseRows = best.base().entrySet().stream()
                .filter(e -> parentValues.contains(e.getKey()))
                .mapToDouble(e -> e.getValue() == null ? 0 : e.getValue()).sum();

        return new com.liusongboyy.guarddata.engine.attribution.CrossDrill.Input(
                best.dimension(), parentValues, child.get().column(),
                base, curr, parentBaseRows);
    }

    /**
     * 父切片内部的分布：{@code child 取值 → 行数}，限定在 {@code parentValues} 内。
     *
     * <p>复用 {@code dimensionDistribution} 的渲染，但加了一层 WHERE：
     * 用 {@code filter} 参数把父维度限定住。**不是取回来再过滤**——
     * 那会把整张表的数据拉进内存。
     */
    private Map<String, Double> distributionWithin(
            long datasourceId, MetricSqlRenderer renderer, TableRow table,
            String parentDim, List<String> parentValues,
            String childDim, LocalDate day) {

        String childType = checkMapper.selectColumnType(table.id(), childDim);
        String parentType = checkMapper.selectColumnType(table.id(), parentDim);

        // 父维度的取值走**参数绑定**，不拼字符串：取值源自数据本身，
        // 一个含引号的商品名就能把 SQL 拆坏
        RenderedSql sql = renderer.crossDistribution(
                table.tableName(), table.snapshot() ? null : table.timeColumn(),
                new com.liusongboyy.guarddata.engine.check.ColumnRef(parentDim, parentType),
                parentValues,
                new com.liusongboyy.guarddata.engine.check.ColumnRef(childDim, childType),
                day, null);

        QueryResult r = executor.execute(String.valueOf(datasourceId), sql).result();
        Map<String, Double> out = new LinkedHashMap<>();
        for (List<Object> row : r.rows()) {
            if (row.size() < 2 || row.get(0) == null) {
                continue;
            }
            String key = String.valueOf(row.get(0));
            double cnt = row.get(1) instanceof Number n ? n.doubleValue() : 0;
            out.merge(key, cnt, Double::sum);
        }
        return out;
    }

    /**
     * 读主异常检查的历史指标点，转成带基带的时间序列。
     *
     * <p>基带**重算**而不是读落库的 baseline_json：与基线视图同一个理由——
     * 改了参数之后历史点应当按新参数解释。
     *
     * <p>窗口取 30 天：再长也未必能覆盖很早的起点，而取数时间会变长。
     * 起点贴着窗口边界时 {@code OnsetFinder} 会标注"可能更早"。
     */
    private List<com.liusongboyy.guarddata.engine.attribution.OnsetFinder.Point>
            loadOnsetSeries(AnomalyRow primary) {
        LocalDateTime end = primary.ts().plusDays(1);
        LocalDateTime start = end.minusDays(30);

        List<com.liusongboyy.guarddata.service.check.MetricPointMapper.MetricPointRow> rows =
                points.selectRange(primary.checkId(), start, end);
        if (rows.isEmpty()) {
            return List.of();
        }

        var spec = com.liusongboyy.guarddata.engine.detect.BaselineSpec.defaults();
        List<com.liusongboyy.guarddata.engine.attribution.OnsetFinder.Point> out =
                new ArrayList<>(rows.size());

        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            List<com.liusongboyy.guarddata.engine.detect.MetricPoint> history =
                    new ArrayList<>(i);
            for (int j = 0; j < i; j++) {
                var h = rows.get(j);
                history.add(new com.liusongboyy.guarddata.engine.detect.MetricPoint(
                        h.value().doubleValue(), h.ts(), h.sampled(),
                        h.sampleRatio() == null ? null : h.sampleRatio().doubleValue()));
            }
            var b = com.liusongboyy.guarddata.engine.detect.BaselineCalculator
                    .compute(history, spec, row.ts());
            out.add(new com.liusongboyy.guarddata.engine.attribution.OnsetFinder.Point(
                    row.ts().toLocalDate(),
                    row.value().doubleValue(),
                    b.judgeable() ? b.center() - 3 * b.sigma() : null,
                    b.judgeable() ? b.center() + 3 * b.sigma() : null));
        }
        return out;
    }

    /**
     * 查一个维度的分布：{@code 取值 → 行数}。
     *
     * <p>维度的 {@code data_type} 从 {@code gd_table_column} 读——
     * ES 的 text 字段要换成 {@code .keyword} 才能 GROUP BY（否则按词分组），
     * 而那个信息只在接入时的快照里。
     */
    private Map<String, Double> distribution(long datasourceId, MetricSqlRenderer renderer,
                                             TableRow table, String dimension, LocalDate day) {
        String dimType = checkMapper.selectColumnType(table.id(), dimension);
        RenderedSql sql = renderer.dimensionDistribution(
                table.tableName(), table.snapshot() ? null : table.timeColumn(),
                new com.liusongboyy.guarddata.engine.check.ColumnRef(dimension, dimType),
                day, null);
        QueryResult r = executor.execute(String.valueOf(datasourceId), sql).result();
        Map<String, Double> out = new LinkedHashMap<>();
        for (List<Object> row : r.rows()) {
            if (row.size() < 2 || row.get(0) == null) {
                continue;
            }
            String key = String.valueOf(row.get(0));
            double cnt = row.get(1) instanceof Number n ? n.doubleValue() : 0;
            out.merge(key, cnt, Double::sum);
        }
        return out;
    }

    /**
     * 从检查的 metric_json 取类型。
     *
     * <p>失败时返回空串而不是抛：L1 的信号匹配是按类型名做的，
     * 取不到只是少一条对照，不该让整个归因失败。
     */
    private String metricTypeOf(CheckRow check) {
        if (check == null || check.metricJson() == null) {
            return "";
        }
        try {
            int i = check.metricJson().indexOf("\"type\"");
            if (i < 0) {
                return "";
            }
            int start = check.metricJson().indexOf('"', i + 6);
            int end = check.metricJson().indexOf('"', start + 1);
            return start < 0 || end < 0 ? "" : check.metricJson().substring(start + 1, end);
        } catch (RuntimeException e) {
            return "";
        }
    }

    private String findingsJson(AttributionResult result) {
        // 手写 JSON：findings 的形状很固定（layer/statement/evidence/sourceRef），
        // 而 evidence 是 Map<String,Object>——用 ObjectMapper 也行，
        // 但这里刻意手工拼，避免"某天有人往 evidence 里塞了个不可序列化的对象"
        // 导致归因整体失败
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < result.findings().size(); i++) {
            Finding f = result.findings().get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"layer\":\"").append(f.layer()).append("\",")
                    .append("\"statement\":\"").append(escape(f.statement())).append("\",")
                    .append("\"sourceRef\":\"").append(escape(f.sourceRef())).append("\",")
                    .append("\"evidence\":{");
            int j = 0;
            for (Map.Entry<String, Object> e : f.evidence().entrySet()) {
                if (j++ > 0) {
                    sb.append(',');
                }
                sb.append('"').append(escape(e.getKey())).append("\":")
                        .append(valueJson(e.getValue()));
            }
            sb.append("}}");
        }
        return sb.append(']').toString();
    }

    private static String valueJson(Object v) {
        if (v == null) {
            return "null";
        }
        if (v instanceof Number) {
            return v.toString();
        }
        return "\"" + escape(String.valueOf(v)) + "\"";
    }

    private String planJson(AttributionPlan plan, List<AttributionPlan.DimensionRef> dims,
                            List<AttributionPlan.DimensionSlices> slices) {
        List<String> tried = slices.stream()
                .map(AttributionPlan.DimensionSlices::dimension).toList();
        return "{\"maxDimensions\":" + plan.maxDimensions()
                + ",\"candidateDimensions\":" + dims.size()
                + ",\"triedDimensions\":[" + String.join(",",
                tried.stream().map(d -> "\"" + escape(d) + "\"").toList()) + "]}";
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    /**
     * 读模型（转发到 Mapper 的 record）。
     *
     * <p>{@code hypothesesJson} 是 M4 的假设数组。**它必须出现在这里**——
     * 只落库不带回的话，接口返回里就没有它，前端以为"没生成"，
     * 而库里明明有。实测踩到过一次。
     */
    public record AttributionRow(long id, long incidentId, long anomalyId, String status,
                                 String stopReason, String findingsJson,
                                 String hypothesesJson, String planJson,
                                 String modelKey, long durationMs) {
        static AttributionRow from(AttributionMapper.AttributionRow r) {
            return new AttributionRow(r.id(), r.incidentId(), r.anomalyId(), r.status(),
                    r.stopReason(), r.findingsJson(), r.hypothesesJson(), r.planJson(),
                    r.modelKey(), r.durationMs());
        }
    }
}
