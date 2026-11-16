package com.liusongboyy.guarddata.engine.incident;

/**
 * 单条异常的严重度。由判定的置信度派生（需求 §5.3）。
 *
 * <h2>为什么是派生的而不是另配一套</h2>
 *
 * <p>置信度已经回答了"这条告警有多可信"，再让人配一个严重度就是
 * 同一件事配两遍——而两个值迟早互相矛盾（置信度 HIGH 但严重度配成 LOW），
 * 且矛盾时没人知道该信哪个。
 *
 * <table>
 *   <tr><th>置信度</th><th>异常严重度</th></tr>
 *   <tr><td>HIGH</td><td>HIGH</td></tr>
 *   <tr><td>MEDIUM</td><td>MEDIUM</td></tr>
 *   <tr><td>LOW</td><td>LOW</td></tr>
 * </table>
 *
 * <p>{@code ERROR} 判定（监控失效）固定 HIGH：**"我们看不见数据了"
 * 比"数据看起来不对"更紧急**——前者意味着所有其它告警都可能已经失效。
 */
public enum AnomalySeverity {

    LOW,
    MEDIUM,
    HIGH;

    /**
     * 由置信度派生。
     *
     * @param confidence 判定的置信度
     */
    public static AnomalySeverity fromConfidence(
            com.liusongboyy.guarddata.engine.detect.Confidence confidence) {
        if (confidence == null) {
            return LOW;
        }
        return switch (confidence) {
            case HIGH -> HIGH;
            case MEDIUM -> MEDIUM;
            case LOW -> LOW;
        };
    }
}
