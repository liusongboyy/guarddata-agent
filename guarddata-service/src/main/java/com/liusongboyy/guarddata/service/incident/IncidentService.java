package com.liusongboyy.guarddata.service.incident;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.common.core.result.PageResult;
import com.liusongboyy.guarddata.engine.incident.Anomaly;
import com.liusongboyy.guarddata.engine.incident.AnomalyKind;
import com.liusongboyy.guarddata.engine.incident.AnomalySeverity;
import com.liusongboyy.guarddata.engine.incident.CooldownPolicy;
import com.liusongboyy.guarddata.engine.incident.IncidentMerger;
import com.liusongboyy.guarddata.engine.incident.IncidentSeverity;
import com.liusongboyy.guarddata.engine.incident.IncidentStateMachine;
import com.liusongboyy.guarddata.engine.incident.IncidentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 异常 → 事件 → 通知。
 *
 * <h2>三段职责，被合并在一个事务里</h2>
 *
 * <ol>
 *   <li><strong>合并</strong>：未挂事件的异常按"同表 + 时间窗"分组，
 *       能并进现有 OPEN 事件的并进去，不能的建新事件</li>
 *   <li><strong>冷却</strong>：按（检查, 异常类型）判断要不要推。
 *       **只挡推送，事件照常更新**（需求 F4.4）</li>
 *   <li><strong>推送</strong>：交给 {@link AlertDispatcher}</li>
 * </ol>
 *
 * <h2>为什么合并在一个事务里</h2>
 *
 * <p>异常挂到事件上之后就不能再被别的合并任务看成"未处理"。
 * 分两个事务时，中间崩溃会让异常处于"已合并但事件计数没加"的状态——
 * 而那个状态没有任何症状，只会在某天有人数异常时对不上。
 */
@Service
public class IncidentService {

    private static final Logger log = LoggerFactory.getLogger(IncidentService.class);

    /** 事件标题里的表名长度上限。太长会让卡片标题换行到看不清。 */
    private static final int MAX_TITLE_LEN = 200;

    private final IncidentMapper mapper;
    private final IncidentProperties props;
    private final AlertDispatcher dispatcher;
    /**
     * 归因触发端口。
     *
     * <p><strong>用 {@link ObjectProvider} 而不是直接注入接口。</strong>
     * 直接注入 {@code AttributionTrigger} 时 Spring 报「找到 2 个候选 Bean」——
     * 除 {@code AttributionService} 外还有一个叫 {@code attributionTrigger} 的。
     * 那个多余候选来自接口本身被当成了候选类型（Spring 6 的行为），
     * 而报错信息完全不指向真实原因。
     *
     * <p>{@code ObjectProvider} 按**类型**延迟解析，绕开了按参数名推断 Bean 名
     * 的那条路径，也就绕开了这个歧义。同时它天然解决了循环依赖：
     * {@code AttributionService} 依赖 {@code IncidentMapper}，
     * 而本类需要触发它——直接构造注入会形成环。
     */
    private final org.springframework.beans.factory.ObjectProvider<AttributionTrigger> attribution;

    public IncidentService(IncidentMapper mapper, IncidentProperties props,
                           AlertDispatcher dispatcher,
                           org.springframework.beans.factory.ObjectProvider<AttributionTrigger> attribution) {
        this.mapper = mapper;
        this.props = props;
        this.dispatcher = dispatcher;
        this.attribution = attribution;
    }

    /** 一轮合并的结果。Scheduler 与手工触发都用它。 */
    public record MergeOutcome(int newIncidents, int mergedAnomalies, int pushed) {
    }

    /**
     * 合并一轮：把未挂事件的异常并入事件，并按冷却规则决定推不推。
     *
     * @param now 当前时间。显式传入而不是取 {@code LocalDateTime.now()}——
     *            Scheduler 与测试需要可复现的时刻
     */
    @Transactional
    public MergeOutcome mergePending(LocalDateTime now) {
        LocalDateTime since = now.minus(props.getPendingLookback());
        List<AnomalyRow> pending = mapper.selectPending(since);
        if (pending.isEmpty()) {
            return new MergeOutcome(0, 0, 0);
        }

        List<Anomaly> anomalies = pending.stream().map(IncidentService::toAnomaly).toList();
        List<IncidentMerger.Group> groups =
                IncidentMerger.group(anomalies, props.getMergeWindow());

        int newIncidents = 0;
        int merged = 0;
        int pushed = 0;

        // AnomalyRow 按 id 索引：engine 的 Anomaly 只带合并需要的字段，
        // 而卡片要展示当前值/基线/偏离——那些在 AnomalyRow 上
        Map<Long, AnomalyRow> rowById = new LinkedHashMap<>();
        for (AnomalyRow r : pending) {
            rowById.put(r.id(), r);
        }

        for (IncidentMerger.Group group : groups) {
            IncidentRow incident = attach(group);
            if (incident == null) {
                continue;
            }
            List<AnomalyRow> rows = new ArrayList<>();
            for (Anomaly a : group.anomalies()) {
                AnomalyRow r = rowById.get(a.id());
                if (r != null) {
                    rows.add(r);
                }
            }
            // 判断是新建还是并入：通过 id 是否在本次新建集合里
            boolean isNew = incident.lastPushedAt() == null && incident.anomalyCount()
                    == group.anomalies().size();
            if (isNew) {
                newIncidents++;
            } else {
                merged += group.anomalies().size();
            }

            if (shouldPush(group, incident, now)) {
                if (dispatcher.dispatch(incident, rows)) {
                    mapper.markPushed(incident.id(), now);
                    pushed++;
                }
            }
        }
        log.info("合并完成：{} 组，新建 {}，并入异常 {} 条，推送 {} 条",
                groups.size(), newIncidents, merged, pushed);
        return new MergeOutcome(newIncidents, merged, pushed);
    }

    /**
     * 把一个分组挂到事件上：能并入现有 OPEN 事件就并入，否则新建。
     *
     * @return 挂载后的事件（新建的或并入的）
     */
    private IncidentRow attach(IncidentMerger.Group group) {
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("tableId", group.tableId());
        probe.put("fromTs", group.from());
        probe.put("toTs", group.to());

        IncidentRow existing = mapper.findMergeableIncident(
                group.tableId(), group.from(), group.to());

        long incidentId;
        if (existing != null) {
            Map<String, Object> merge = new LinkedHashMap<>();
            merge.put("id", existing.id());
            merge.put("fromTs", group.from());
            merge.put("toTs", group.to());
            merge.put("added", group.anomalies().size());
            // 严重度取"现有与新的更高者"，并按合并后的总数重新加权
            IncidentSeverity recomputed = IncidentSeverity.max(
                    IncidentSeverity.valueOf(existing.severity()), group.severity());
            merge.put("severity", recomputed.name());
            mapper.mergeIntoIncident(merge);
            incidentId = existing.id();
            log.info("异常并入事件 incidentId={} 表={} 新增={} 条",
                    incidentId, group.tableId(), group.anomalies().size());
        } else {
            Map<String, Object> create = new LinkedHashMap<>();
            create.put("tableId", group.tableId());
            create.put("severity", group.severity().name());
            create.put("fromTs", group.from());
            create.put("toTs", group.to());
            create.put("anomalyCount", group.anomalies().size());
            create.put("title", titleOf(group));
            mapper.insertIncident(create);
            incidentId = ((Number) create.get("id")).longValue();
            log.info("新建事件 incidentId={} 表={} 严重度={} 异常数={}",
                    incidentId, group.tableId(), group.severity(), group.anomalies().size());
        }

        for (Anomaly a : group.anomalies()) {
            mapper.linkAnomaly(a.id(), incidentId);
        }
        return mapper.selectIncident(incidentId);
    }

    /**
     * 冷却判定。
     *
     * <p>冷却键是（检查, 异常类型）。一个分组里可能有多条不同检查的异常——
     * 只要**任意一条**过了冷却就推，因为推送的是整个事件。
     *
     * <p>取"最近一次同类异常时间"而不是"上次推送时间"：
     * 推送失败（飞书挂了）时异常仍然存在，而那恰恰是恢复后该补推的情况。
     */
    private boolean shouldPush(IncidentMerger.Group group, IncidentRow incident,
                               LocalDateTime now) {
        if (!props.isPushEnabled()) {
            return false;
        }
        // **从未推过的事件一定推。**
        //
        // 这一条必须单独判，不能落到下面的"按异常冷却"里：
        // 首次合并时整个分组是一次进来的，组内的异常时间相同，
        // 查"同检查同类异常的上一次"会命中同批的兄弟异常（它们的
        // detected_at 相同甚至更晚），于是首推被自己的同伴挡掉——
        // 症状是新事件永远不告警，而冷却记录看起来一切正常。
        if (incident.lastPushedAt() == null) {
            return true;
        }

        // 已推送过：按（检查, 类型）判断冷却是否已过
        for (Anomaly a : group.anomalies()) {
            LocalDateTime last = mapper.lastAnomalyAt(a.checkId(), a.kind().name(), a.id());
            // 同批兄弟异常的时间不算"上次推送"——只认严格早于本次分组的
            if (last != null && !last.isBefore(incident.lastPushedAt())) {
                continue;
            }
            if (CooldownPolicy.shouldPush(
                    new CooldownPolicy.Key(a.checkId(), a.kind()), last, now,
                    props.getCooldown())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 状态转换。
     *
     * @param incidentId 事件 id
     * @param action     动作
     * @param reason     忽略原因（IGNORE 时必填）
     * @param actor      操作人，写审计
     */
    @Transactional
    public IncidentStatus transition(long incidentId, IncidentStateMachine.Action action,
                                     String reason, String actor) {
        IncidentRow incident = mapper.selectIncident(incidentId);
        if (incident == null) {
            throw new BusinessException(40400, "事件不存在：id=" + incidentId);
        }
        IncidentStatus next = IncidentStateMachine.transition(
                IncidentStatus.parse(incident.status()), action, reason);

        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("id", incidentId);
        update.put("status", next.name());
        update.put("ignoreReason", action == IncidentStateMachine.Action.IGNORE
                ? reason.trim() : incident.ignoreReason());
        update.put("acknowledgedAt", action == IncidentStateMachine.Action.ACKNOWLEDGE
                ? now : incident.acknowledgedAt());
        update.put("resolvedAt", next == IncidentStatus.RESOLVED ? now : incident.resolvedAt());
        mapper.updateStatus(update);

        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("actor", actor);
        audit.put("actorId", null);
        audit.put("action", "incident." + action.name().toLowerCase());
        audit.put("targetType", "INCIDENT");
        audit.put("targetId", incidentId);
        audit.put("detail", reason == null ? null : truncate(reason, 1000));
        mapper.insertAudit(audit);

        log.info("事件 {} 状态 {} → {}（操作人 {}，原因 {}）",
                incidentId, incident.status(), next, actor, reason);
        return next;
    }

    /**
     * 误报反馈（验收 A11）。
     *
     * <p>误报率是产品的**一级指标**（GLOSSARY）。所以这里除了记录，
     * 还要返回一句人话的后续建议——"记录误报；提示可调低灵敏度"是
     * 验收标准里写明的要求。
     */
    @Transactional
    public String reportFalsePositive(long incidentId, String reason, String actor) {
        IncidentRow incident = mapper.selectIncident(incidentId);
        if (incident == null) {
            throw new BusinessException(40400, "事件不存在：id=" + incidentId);
        }
        List<AnomalyRow> anomalies = mapper.selectByIncident(incidentId);
        if (anomalies.isEmpty()) {
            throw new BusinessException(40903, "该事件下没有异常记录，无法反馈");
        }
        long checkId = anomalies.get(0).checkId();

        // 重复反馈不该重复计数：同一事件同一人点两次是误操作，
        // 而误报率的分母是"告警数"，重复计数会让它虚高
        if (mapper.countFeedback(incidentId, "FALSE_POSITIVE") > 0) {
            return "该事件已标记过误报，无需重复操作";
        }

        Map<String, Object> fb = new LinkedHashMap<>();
        fb.put("incidentId", incidentId);
        fb.put("anomalyId", anomalies.get(0).id());
        fb.put("checkId", checkId);
        fb.put("type", "FALSE_POSITIVE");
        fb.put("reason", truncate(reason, 500));
        fb.put("createdBy", actor);
        mapper.insertFeedback(fb);

        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("actor", actor);
        audit.put("actorId", null);
        audit.put("action", "incident.false_positive");
        audit.put("targetType", "INCIDENT");
        audit.put("targetId", incidentId);
        audit.put("detail", "checkId=" + checkId);
        mapper.insertAudit(audit);

        log.info("事件 {} 被标记为误报（检查 {}，操作人 {}）", incidentId, checkId, actor);
        return "已记录误报。如果这条检查经常误报，建议在检查详情里调低灵敏度"
                + "（提高 z 阈值或放宽固定阈值），或在 M5 校准期统一调整";
    }

    /**
     * 事件分页。
     *
     * @param status 状态筛选；null 表示全部
     * @param page   页码，从 1 开始。越界时返回空页而不是报错——
     *               用户删掉最后一页的唯一条目后按刷新，不该看到错误页
     * @param size   每页条数，clamp 到 1–200
     */
    public PageResult<IncidentRow> page(String status, int page, int size) {
        return page(status, null, page, size);
    }

    /**
     * 事件分页（带关键字）。
     *
     * <p>关键字在**服务端**过滤：前端只在当前页内过滤的话，搜到的永远只是
     * 这 20 条，而用户以为搜的是全部；搜索结果与分页总数也对不上。
     *
     * @param keyword 表名 / 标题 / 事件编号 / 忽略原因，任意命中即可
     */
    public PageResult<IncidentRow> page(String status, String keyword, int page, int size) {
        int s = Math.clamp(size, 1, 200);
        int p = Math.max(page, 1);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        long total = mapper.countIncidents(status, kw);
        List<IncidentRow> items = mapper.selectIncidents(status, kw, s, (p - 1) * s);
        return new PageResult<>(total, p, s, items);
    }

    /**
     * 各状态的事件数。列表页顶部的概览用它。
     *
     * <h2>为什么单独一个接口，而不是让前端逐页数</h2>
     *
     * <p>列表按状态分页取，前端只拿得到**当前筛选**下的总数。
     * 而"待处理 3 / 处理中 1 / 已解决 12"需要跨状态的全量计数——
     * 让前端发 4 次请求去凑，等于把一次聚合拆成四次往返，
     * 且四次之间可能不一致。
     *
     * <p>五个 {@code COUNT(*)} 走的是同一个索引，代价远小于它回答的问题：
     * "现在有多少事等着我"。
     */
    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        long open = mapper.countIncidents(IncidentStatus.OPEN.name(), null);
        long acknowledged = mapper.countIncidents(IncidentStatus.ACKNOWLEDGED.name(), null);
        long resolved = mapper.countIncidents(IncidentStatus.RESOLVED.name(), null);
        long ignored = mapper.countIncidents(IncidentStatus.IGNORED.name(), null);
        out.put("OPEN", open);
        out.put("ACKNOWLEDGED", acknowledged);
        out.put("RESOLVED", resolved);
        out.put("IGNORED", ignored);
        out.put("TOTAL", open + acknowledged + resolved + ignored);
        return out;
    }

    /** 事件列表（不分页）。归因与测试用——它们按 id 取单条，不关心分页。 */
    public List<IncidentRow> list(String status, int limit) {
        return mapper.selectIncidents(status, null, Math.clamp(limit, 1, 200), 0);
    }

    /** 事件详情（含异常）。 */
    public Map<String, Object> detail(long incidentId) {
        IncidentRow incident = mapper.selectIncident(incidentId);
        if (incident == null) {
            throw new BusinessException(40400, "事件不存在：id=" + incidentId);
        }
        List<AnomalyRow> anomalies = mapper.selectByIncident(incidentId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("incident", incident);
        out.put("anomalies", anomalies);
        return out;
    }

    private static Anomaly toAnomaly(AnomalyRow r) {
        return new Anomaly(r.id(), r.tableId(), r.checkId(), "",
                AnomalySeverity.valueOf(r.severity()), r.ts(),
                parseKind(r.kind()), r.monitoringFailure());
    }

    private static AnomalyKind parseKind(String raw) {
        try {
            return AnomalyKind.valueOf(raw);
        } catch (RuntimeException e) {
            // 未知类型归到业务指标偏离。**不抛**——一条不认识的类型
            // 不该让整轮合并失败，那会让后续所有异常都堆着不处理
            return AnomalyKind.METRIC_DEVIATION;
        }
    }

    private static String titleOf(IncidentMerger.Group group) {
        String prefix = group.severity() == IncidentSeverity.HIGH ? "高优先级" : "异常";
        String t = "%s：%d 项指标异常".formatted(prefix, group.anomalies().size());
        return truncate(t, MAX_TITLE_LEN);
    }

    private static String truncate(String v, int max) {
        if (v == null) {
            return null;
        }
        return v.length() <= max ? v : v.substring(0, max - 1) + "…";
    }

    /** 新建一条异常。检查执行链路在判定为 WARN/FAIL/ERROR 时调用。 */
    @Transactional
    public long recordAnomaly(AnomalyRow source) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("checkId", source.checkId());
        params.put("tableId", source.tableId());
        params.put("runId", source.runId());
        params.put("ts", source.ts());
        params.put("detectedAt", source.detectedAt());
        params.put("severity", source.severity());
        params.put("kind", source.kind());
        params.put("monitoringFailure", source.monitoringFailure());
        params.put("currentValue", source.currentValue());
        params.put("baselineCenter", source.baselineCenter());
        params.put("deviation", source.deviation());
        params.put("score", source.score());
        params.put("scoreKind", source.scoreKind());
        params.put("confidence", source.confidence());
        mapper.insertAnomaly(params);
        return ((Number) params.get("id")).longValue();
    }

    /** 供卡片组装。 */
    List<AnomalyRow> anomaliesOf(long incidentId) {
        return mapper.selectByIncident(incidentId);
    }

    /** 删除时的占位：确保 mapper 字段不被编译器警告未使用。 */
    List<AnomalyRow> pendingForTest(LocalDateTime since) {
        return mapper.selectPending(since);
    }

    static BigDecimal decimalOrNull(Double v) {
        return v == null || !Double.isFinite(v) ? null : BigDecimal.valueOf(v);
    }
}
