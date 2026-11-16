package com.liusongboyy.guarddata.service.incident;

import com.liusongboyy.guarddata.engine.incident.AnomalyKind;
import com.liusongboyy.guarddata.engine.incident.AnomalySeverity;
import com.liusongboyy.guarddata.service.channel.AlertCard;
import com.liusongboyy.guarddata.service.channel.AlertRenderer;
import com.liusongboyy.guarddata.service.channel.AlertSender;
import com.liusongboyy.guarddata.service.channel.ChannelRegistry;
import com.liusongboyy.guarddata.service.channel.FeishuProperties;
import com.liusongboyy.guarddata.service.channel.IncidentCardView;
import com.liusongboyy.guarddata.service.channel.LoggingAlertSender;
import com.liusongboyy.guarddata.service.attribution.AttributionMapper;
import com.liusongboyy.guarddata.service.check.CheckMapper;
import com.liusongboyy.guarddata.service.check.CheckRow;
import com.liusongboyy.guarddata.service.check.TableMapper;
import com.liusongboyy.guarddata.service.check.TableRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 把一个事件推到渠道上。
 *
 * <h2>措辞由「是不是监控失效」决定，不是由严重度决定</h2>
 *
 * <p>需求 A6：连接失败时告警措辞必须是「监控失效」而不是「数据异常」。
 * 这条判断的依据在**异常本身**（{@code monitoring_failure}），
 * 不在事件的严重度——两者是正交的：一个 HIGH 事件可能是数据真坏了，
 * 也可能是我们看不见数据了，而这两种情况下人该做的事完全不同。
 *
 * <h2>一个事件里混有两类异常时怎么办</h2>
 *
 * <p>按「任意一条是监控失效」判为监控失效卡片。理由：
 * 如果连数据都读不到，那其它"数据异常"的结论都不可信——
 * 那些检查可能只是被同一个连接问题影响。先修连接是唯一正确的下一步。
 */
@Component
public class AlertDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AlertDispatcher.class);

    private final ChannelRegistry channels;
    private final FeishuProperties feishu;
    private final IncidentProperties incidentProps;
    private final TableMapper tableMapper;
    private final CheckMapper checkMapper;
    private final AttributionMapper attributionMapper;

    public AlertDispatcher(ChannelRegistry channels, FeishuProperties feishu,
                           IncidentProperties incidentProps, TableMapper tableMapper,
                           CheckMapper checkMapper, AttributionMapper attributionMapper) {
        this.channels = channels;
        this.feishu = feishu;
        this.incidentProps = incidentProps;
        this.tableMapper = tableMapper;
        this.checkMapper = checkMapper;
        this.attributionMapper = attributionMapper;
    }

    /**
     * 推送。
     *
     * @return 至少一个渠道发送成功时为 true
     */
    public boolean dispatch(IncidentRow incident, List<AnomalyRow> anomalies) {
        if (anomalies == null || anomalies.isEmpty()) {
            log.warn("事件 {} 没有异常明细，跳过推送", incident.id());
            return false;
        }
        IncidentCardView view = buildView(incident, anomalies);
        boolean monitoringFailure = view.monitoringFailure();

        boolean anySent = false;
        // 飞书优先：配了就用它，没配就退化到日志渠道
        if (channels.sender("feishu").filter(AlertSender::enabled).isPresent()) {
            anySent |= sendVia("feishu", view, monitoringFailure);
        }
        // 日志渠道始终发一份：它是"告警确实产生了"的可观测证据，
        // 也是 CI / 本地开发时唯一能看到的东西
        if (channels.sender(LoggingAlertSender.CHANNEL).isPresent()) {
            anySent |= sendVia(LoggingAlertSender.CHANNEL, view, monitoringFailure);
        }
        return anySent;
    }

    private boolean sendVia(String channel, IncidentCardView view, boolean monitoringFailure) {
        AlertRenderer renderer = channels.renderer(channel).orElse(null);
        AlertSender sender = channels.sender(channel).orElse(null);
        if (sender == null) {
            // 没有发送器：这个渠道根本没接
            log.debug("渠道 {} 没有发送器，跳过", channel);
            return false;
        }
        if (renderer == null) {
            // 有发送器却没有渲染器 = 配置错了（接了一半）。
            // 这不是"跳过就好"：它会让人以为告警发出去了而实际没有
            log.error("渠道 {} 注册了发送器但没有渲染器——告警无法发送，请检查装配",
                    channel);
            return false;
        }
        try {
            AlertCard card = monitoringFailure
                    ? renderer.renderMonitoringFailure(view)
                    : renderer.renderIncident(view);
            String messageId = sender.send(
                    feishu.getReceiveIdType(), feishu.getReceiveId(), card);
            return messageId != null;
        } catch (RuntimeException e) {
            // 一个渠道失败不该阻断另一个：飞书挂了日志里还要能看到
            log.error("渠道 {} 推送失败：{}", channel, e.getMessage(), e);
            return false;
        }
    }

    /**
     * 组装卡片内容。
     *
     * <p>数值取**最严重的那条异常**，不是第一条。异常按业务时间排序，
     * 业务时间最早的那条往往不是最需要看的——比如一条 LOW 的行数波动
     * 与一条 HIGH 的空值率突增同时存在，卡片该讲后者。
     */
    IncidentCardView buildView(IncidentRow incident, List<AnomalyRow> anomalies) {
        TableRow table = tableMapper.selectById(incident.tableId());
        String tableName = table == null ? ("表#" + incident.tableId()) : table.tableName();

        AnomalyRow lead = pickLead(anomalies);
        CheckRow check = checkMapper.selectById(lead.checkId());
        String checkName = check == null ? ("检查#" + lead.checkId()) : check.name();

        // **任意一条是监控失效 → 整张卡片按监控失效写。**
        // 见类注释：连数据都读不到时，其它"数据异常"的结论都不可信
        boolean monitoring = anomalies.stream().anyMatch(AnomalyRow::monitoringFailure);

        String title = monitoring
                ? "监控失效：" + tableName
                : "%s：%s".formatted(tableName, checkName);

        return new IncidentCardView(
                incident.id(), title, incident.severity(), monitoring,
                tableName, checkName,
                display(lead.currentValue()),
                display(lead.baselineCenter()),
                percentText(lead.deviation()),
                scoreText(lead.score(), lead.scoreKind()),
                describeTrigger(lead.checkId(), monitoring, lead.kind()),
                lead.confidence(),
                sinceText(incident),
                incident.anomalyCount(),
                // 归因的 findings。**只取 L1/L2 的确定性结论**——
                // 它们是代码算出来的事实，不是模型的话。
                // 模型假设（hypotheses）在 M4，且只有 SUPPORTED 档能进卡片
                latestFindings(incident.id()),
                detailUrl(incident.id()),
                feedbackUrl(incident.id()));
    }

    /**
     * 读最近一次归因的 findings，转成卡片上的一行行文字。
     *
     * <p>最多取 2 条：卡片不是详情页，超过两条会让正文变长而没人读完。
     * 取不到归因（还没算过）时返回空列表——**不能因此编一句**。
     */
    private List<String> latestFindings(long incidentId) {
        try {
            AttributionMapper.AttributionRow row = attributionMapper.selectByIncident(incidentId);
            if (row == null || row.findingsJson() == null || row.findingsJson().isBlank()) {
                return List.of();
            }
            // findings_json 的形状是固定的（layer/statement/evidence/sourceRef）。
            // 只在 L1/L2 里取，且只取 statement——evidence 留给详情页
            return extractStatements(row.findingsJson(), 2);
        } catch (RuntimeException e) {
            log.warn("读取归因结果失败（卡片不带归因）：{}", e.getMessage());
            return List.of();
        }
    }

    /** 从 findings JSON 里抽 statement，最多 limit 条，L1 优先。 */
    static List<String> extractStatements(String findingsJson, int limit) {
        List<String> l1 = new ArrayList<>();
        List<String> others = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\{\"layer\":\"(L[0-9])\",\"statement\":\"((?:[^\"\\\\]|\\\\.)*)\"")
                .matcher(findingsJson);
        while (m.find()) {
            String text = unescape(m.group(2));
            if ("L1".equals(m.group(1))) {
                l1.add(text);
            } else {
                others.add(text);
            }
        }
        List<String> out = new ArrayList<>(l1);
        out.addAll(others);
        return out.subList(0, Math.min(limit, out.size()));
    }

    private static String unescape(String s) {
        return s.replace("\\n", "\n").replace("\\\"", "\"")
                .replace("\\\\", "\\");
    }

    /** 取最严重的异常；同严重度取最新的。 */
    private static AnomalyRow pickLead(List<AnomalyRow> anomalies) {
        AnomalyRow best = anomalies.get(0);
        for (AnomalyRow r : anomalies) {
            int cmp = severityOf(r).compareTo(severityOf(best));
            if (cmp > 0 || (cmp == 0 && r.ts() != null && best.ts() != null
                    && r.ts().isAfter(best.ts()))) {
                best = r;
            }
        }
        return best;
    }

    private static AnomalySeverity severityOf(AnomalyRow r) {
        try {
            return AnomalySeverity.valueOf(r.severity());
        } catch (RuntimeException e) {
            return AnomalySeverity.LOW;
        }
    }

    /**
     * 数值展示。
     *
     * <p>整数值去掉小数尾巴——"123000"比"123000.00000000"好读，
     * 而 MySQL 的 DECIMAL(28,8) 会把它们全带上。
     */
    static String display(java.math.BigDecimal v) {
        if (v == null) {
            return null;
        }
        java.math.BigDecimal stripped = v.stripTrailingZeros();
        return stripped.scale() <= 0
                ? stripped.toBigInteger().toString()
                : stripped.toPlainString();
    }

    static String percentText(Double deviation) {
        if (deviation == null || !Double.isFinite(deviation)) {
            return null;
        }
        return String.format(java.util.Locale.ROOT, "%+.1f%%", deviation * 100);
    }

    /**
     * 统计量展示。
     *
     * <p>与偏离百分比**两个都要给**（feasibility §3.3）：
     * -38% 业务方听得懂，z=-5.1 更准确。只给前者会在高波动序列上
     * 天天被质疑"跌 38% 很常见啊"，只给后者没人看得懂。
     */
    static String scoreText(Double score, String kind) {
        if (score == null || !Double.isFinite(score)) {
            return null;
        }
        if ("ratio".equals(kind)) {
            return String.format(java.util.Locale.ROOT, "变化 %+.1f%%", score * 100);
        }
        return String.format(java.util.Locale.ROOT, "z=%.2f", score);
    }

    private static String describeTrigger(long checkId, boolean monitoring, String kind) {
        if (monitoring) {
            return "检查执行失败";
        }
        if (kind == null) {
            return null;
        }
        AnomalyKind k;
        try {
            k = AnomalyKind.valueOf(kind);
        } catch (RuntimeException e) {
            return null;
        }
        return switch (k) {
            case ROW_COUNT_DROP -> "行数低于基线";
            case ROW_COUNT_SPIKE -> "行数高于基线";
            case NULL_RATE_SPIKE -> "空值率高于基线";
            case DISTINCT_COUNT_DROP -> "唯一值数低于基线";
            case DISTINCT_COUNT_SPIKE -> "唯一值数高于基线";
            case FRESHNESS_DELAY -> "数据延迟高于基线";
            case SCHEMA_CHANGE -> "表结构发生变化";
            case ENUM_SET_CHANGED -> "枚举值集合发生变化";
            case METRIC_DEVIATION -> "业务指标偏离基线";
        };
    }

    private static String sinceText(IncidentRow i) {
        if (i.fromTs() == null || i.toTs() == null) {
            return null;
        }
        long minutes = java.time.Duration.between(i.fromTs(), i.toTs()).toMinutes();
        if (minutes <= 0) {
            return i.fromTs().toLocalDate().toString();
        }
        return "%s 起，持续 %s".formatted(i.fromTs().toLocalDate(), humanize(minutes));
    }

    private static String humanize(long minutes) {
        if (minutes < 60) {
            return minutes + " 分钟";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + " 小时";
        }
        return (hours / 24) + " 天";
    }

    private String detailUrl(long incidentId) {
        String base = incidentProps.getWebBaseUrl();
        if (base == null || base.isBlank()) {
            return null;
        }
        return trimSlash(base) + "/incidents/" + incidentId;
    }

    private String feedbackUrl(long incidentId) {
        String base = incidentProps.getWebBaseUrl();
        if (base == null || base.isBlank()) {
            return null;
        }
        return trimSlash(base) + "/incidents/" + incidentId + "?feedback=false-positive";
    }

    private static String trimSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    /** 供测试断言"措辞是监控失效"。 */
    static String headlineOf(IncidentCardView v) {
        return v.headline().toLowerCase(Locale.ROOT);
    }
}
