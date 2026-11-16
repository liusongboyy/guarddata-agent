package com.liusongboyy.guarddata.engine.incident;

/**
 * 事件严重度（需求 F4.3）。**由异常派生，不是人配的。**
 *
 * <p>{@code LOW} / {@code MEDIUM} / {@code HIGH}，对应告警走哪条路：
 *
 * <table>
 *   <tr><th>严重度</th><th>路径</th></tr>
 *   <tr><td>HIGH</td><td>飞书实时推送</td></tr>
 *   <tr><td>MEDIUM</td><td>日报</td></tr>
 *   <tr><td>LOW</td><td>只在 Web 上显示</td></tr>
 * </table>
 *
 * <h2>为什么数量要加权</h2>
 *
 * <p>「5 个指标同时异常，比 1 个更可能是真问题」。单个 MEDIUM 可能是噪声，
 * 但三个 MEDIUM 同时出现说明它们大概率是同一件事的多个表征——
 * 而这恰恰是最该立刻看的情况。
 *
 * <p>加权的方向只能是往上：多个 LOW 不升 HIGH。低置信度的异常本来就
 * "只在 Web 显示"，数量再多也不该开始实时打扰人——那正是告警风暴的起点。
 */
public enum IncidentSeverity {

    LOW,
    MEDIUM,
    HIGH;

    /**
     * 由异常严重度与数量算事件严重度。
     *
     * <p>规则：
     * <ul>
     *   <li>有任何 HIGH → HIGH</li>
     *   <li>≥3 个 MEDIUM → HIGH（共振）</li>
     *   <li>1–2 个 MEDIUM → MEDIUM</li>
     *   <li>全是 LOW → LOW（数量不升档）</li>
     * </ul>
     *
     * @param worst   组内最高的异常严重度
     * @param count   组内异常条数，&lt;= 0 时按 1 处理
     */
    public static IncidentSeverity of(AnomalySeverity worst, int count) {
        if (worst == null) {
            throw new IllegalArgumentException("异常严重度不能为空");
        }
        int n = Math.max(count, 1);
        return switch (worst) {
            case HIGH -> HIGH;
            case MEDIUM -> n >= 3 ? HIGH : MEDIUM;
            // LOW 再多也不升：低置信度的东西不该因为数量多而开始实时打扰
            case LOW -> LOW;
        };
    }

    /** 取两者中更高的。合并事件时用它。 */
    public static IncidentSeverity max(IncidentSeverity a, IncidentSeverity b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.compareTo(b) >= 0 ? a : b;
    }

    /** 是否值得实时推送。 */
    public boolean realtime() {
        return this == HIGH;
    }
}
