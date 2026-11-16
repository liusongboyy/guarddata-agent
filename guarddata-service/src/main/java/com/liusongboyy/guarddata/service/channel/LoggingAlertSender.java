package com.liusongboyy.guarddata.service.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 把告警写进日志的"渠道"。
 *
 * <h2>它同时是 renderer 与 sender</h2>
 *
 * <p>{@link AlertDispatcher} 要求"某渠道的 renderer 与 sender 都在"才会发送——
 * 那条规则防的是"渲染器与发送器不是同一个渠道"这类错配。
 * 而日志渠道的渲染就是"把视图转成一段人读的文本"，没有格式包袱，
 * 所以同一个类实现两个接口最简单，也自动满足那条规则。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>M2 的验收标准里有一条是「continuous 异常只推 1 次」——要验证它，
 * 必须有**一个能计数的渠道**。而飞书在 CI 里既没凭证也不该被真的打扰。
 *
 * <p>它同时是本地开发时的默认渠道：没配飞书时告警不该消失，
 * 而应该落在日志里，让人看到"如果有飞书，这条就会被推出去"。
 */
@Component
public class LoggingAlertSender implements AlertSender, AlertRenderer {

    private static final Logger log = LoggerFactory.getLogger(LoggingAlertSender.class);

    /** 渠道标识。与飞书并列，互不影响。 */
    public static final String CHANNEL = "log";

    private final java.util.concurrent.atomic.AtomicInteger sentCount =
            new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public String send(String receiveIdType, String receiveId, AlertCard card) {
        int n = sentCount.incrementAndGet();
        log.warn("[告警-{}] {} -> {}：{}", n, receiveId,
                card.channel(), String.valueOf(card.payload()));
        return "log-" + n;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    // ── AlertRenderer ──

    @Override
    public AlertCard renderIncident(IncidentCardView v) {
        return new AlertCard(CHANNEL, plainText(v, false));
    }

    @Override
    public AlertCard renderMonitoringFailure(IncidentCardView v) {
        return new AlertCard(CHANNEL, plainText(v, true));
    }

    /** 纯文本。字段顺序与飞书卡片一致，便于对照排查。 */
    private static String plainText(IncidentCardView v, boolean monitoring) {
        StringBuilder sb = new StringBuilder(v.headline());
        if (monitoring) {
            sb.append("\n  监控失效：检查没能跑成，当前看不到这张表的数据。")
              .append("这不代表数据有问题——代表我们暂时无法判断。");
            if (v.triggeredBy() != null) {
                sb.append("\n  原因：").append(v.triggeredBy());
            }
        } else {
            if (v.currentValue() != null) {
                sb.append("\n  当前值：").append(v.currentValue());
            }
            if (v.baselineValue() != null) {
                sb.append("\n  基线：").append(v.baselineValue());
            }
            if (v.deviationText() != null) {
                sb.append("\n  偏离：").append(v.deviationText());
            }
            if (v.scoreText() != null) {
                sb.append("\n  判定依据：").append(v.scoreText());
                if (v.triggeredBy() != null) {
                    sb.append("（").append(v.triggeredBy()).append("）");
                }
            }
        }
        if (v.sinceText() != null) {
            sb.append("\n  时间：").append(v.sinceText());
        }
        if (v.anomalyCount() > 1) {
            sb.append("\n  同时异常：").append(v.anomalyCount()).append(" 项");
        }
        for (String f : v.bestFinding()) {
            if (f != null && !f.isBlank()) {
                sb.append("\n  原因候选：").append(f);
            }
        }
        return sb.toString();
    }

    /** 已发送条数。测试与运维观察用。 */
    public int sentCount() {
        return sentCount.get();
    }
}
