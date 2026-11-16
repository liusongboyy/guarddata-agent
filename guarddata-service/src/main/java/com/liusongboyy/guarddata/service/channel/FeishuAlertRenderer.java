package com.liusongboyy.guarddata.service.channel;

import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 飞书卡片渲染。
 *
 * <h2>措辞是核心，不是装饰</h2>
 *
 * <p>需求 A6 要求「监控失效」与「数据异常」的措辞完全不同。这不是礼貌问题：
 *
 * <ul>
 *   <li>看到"数据异常"，人的第一反应是去查数据、问上游</li>
 *   <li>看到"监控失效"，正确的第一反应是去查连接、查权限</li>
 * </ul>
 *
 * <p>把前者说成后者，会让人在错误的方向上花掉半小时，而真问题是
 * 数据库连不上——此时其它所有检查的结果也都不可信。
 *
 * <h2>卡片元素顺序</h2>
 *
 * <ol>
 *   <li>标题（标记颜色区分严重度）</li>
 *   <li>当前值 vs 基线 —— 一眼看出"差多少"</li>
 *   <li>一条最优归因 —— **只有 SUPPORTED 档**，UNVERIFIED 不进卡片</li>
 *   <li>按钮：查看详情 / 这是误报</li>
 * </ol>
 */
@Component
public class FeishuAlertRenderer implements AlertRenderer {

    /** 渠道标识。 */
    public static final String CHANNEL = "feishu";

    private final ObjectMapper json;

    public FeishuAlertRenderer(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public AlertCard renderIncident(IncidentCardView v) {
        return new AlertCard(CHANNEL, build(v, false));
    }

    @Override
    public AlertCard renderMonitoringFailure(IncidentCardView v) {
        return new AlertCard(CHANNEL, build(v, true));
    }

    private String build(IncidentCardView v, boolean monitoringFailure) {
        List<Map<String, Object>> elements = new ArrayList<>();

        // ---- 要点区 ----
        StringBuilder facts = new StringBuilder();
        if (monitoringFailure) {
            facts.append("**监控失效**：检查没能跑成，当前看不到这张表的数据。\n");
            facts.append("这不代表数据有问题——代表我们暂时无法判断。\n");
        } else {
            facts.append("**当前值**：").append(nullToDash(v.currentValue())).append("\n");
            if (v.baselineValue() != null) {
                facts.append("**基线**：").append(v.baselineValue()).append("\n");
            }
            if (v.deviationText() != null) {
                facts.append("**偏离**：").append(v.deviationText()).append("\n");
            }
        }
        if (v.scoreText() != null && !monitoringFailure) {
            facts.append("**判定依据**：").append(v.scoreText());
            if (v.triggeredBy() != null) {
                facts.append("（").append(v.triggeredBy()).append("）");
            }
            facts.append("\n");
        }
        if (monitoringFailure && v.triggeredBy() != null) {
            facts.append("**原因**：").append(v.triggeredBy()).append("\n");
        }
        if (v.sinceText() != null) {
            facts.append("**时间**：").append(v.sinceText()).append("\n");
        }
        if (v.anomalyCount() > 1) {
            // 数量要显式说：5 个指标同时异常比 1 个更像是真问题
            facts.append("**同时异常**：").append(v.anomalyCount()).append(" 项\n");
        }

        elements.add(md(facts.toString().trim()));

        // ---- 归因（只有 SUPPORTED 档进卡片） ----
        if (!v.bestFinding().isEmpty()) {
            elements.add(md("**最可能的原因**"));
            for (String finding : v.bestFinding()) {
                if (finding == null || finding.isBlank()) {
                    continue;
                }
                elements.add(md("• " + finding));
            }
        }

        // ---- 按钮 ----
        List<Map<String, Object>> actions = new ArrayList<>();
        if (v.detailUrl() != null && !v.detailUrl().isBlank()) {
            actions.add(button("查看详情", v.detailUrl(), "primary"));
        }
        if (v.feedbackUrl() != null && !v.feedbackUrl().isBlank()) {
            actions.add(button("这是误报", v.feedbackUrl(), "default"));
        }
        if (!actions.isEmpty()) {
            Map<String, Object> actionBlock = new LinkedHashMap<>();
            actionBlock.put("tag", "action");
            actionBlock.put("actions", actions);
            elements.add(actionBlock);
        }

        // 没有详情链接时给一句说明，免得用户以为卡片坏了
        if (actions.isEmpty()) {
            elements.add(note("未配置管理台地址，无法提供详情链接。"
                    + "设置 guarddata.web.base-url 后会出现按钮。"));
        }

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("config", Map.of("wide_screen_mode", true));
        card.put("header", header(v, monitoringFailure));
        card.put("elements", elements);

        try {
            return json.writeValueAsString(card);
        } catch (Exception e) {
            // 序列化失败说明卡片结构里塞了不可序列化的东西——是程序缺陷。
            // 但此刻正在发告警，抛出去会让整条告警链路断掉；
            // 退化成纯文本至少能把信息送达
            return "{\"config\":{\"wide_screen_mode\":true},"
                    + "\"header\":{\"title\":{\"tag\":\"plain_text\",\"content\":\""
                    + escape(v.headline()) + "\"}},"
                    + "\"elements\":[{\"tag\":\"markdown\",\"content\":\""
                    + escape(facts.toString()) + "\"}]}";
        }
    }

    private Map<String, Object> header(IncidentCardView v, boolean monitoringFailure) {
        // 监控失效用灰色而不是红色：红色会让人以为数据出了问题，
        // 而真实情况是我们看不见数据。视觉信号必须与事实一致
        String template = monitoringFailure ? "grey" : switch (v.severity()) {
            case "HIGH" -> "red";
            case "MEDIUM" -> "orange";
            default -> "blue";
        };
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("template", template);
        header.put("title", Map.of("tag", "plain_text", "content", v.headline()));
        return header;
    }

    private static Map<String, Object> md(String content) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("tag", "markdown");
        e.put("content", content);
        return e;
    }

    private static Map<String, Object> note(String content) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("tag", "note");
        e.put("elements", List.of(Map.of("tag", "plain_text", "content", content)));
        return e;
    }

    private static Map<String, Object> button(String text, String url, String type) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("tag", "button");
        b.put("text", Map.of("tag", "plain_text", "content", text));
        b.put("type", type);
        b.put("url", url);
        return b;
    }

    private static String nullToDash(String v) {
        return v == null || v.isBlank() ? "-" : v;
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n");
    }
}
