package com.liusongboyy.guarddata.engine.detect;

/**
 * 置信度。**它不是装饰**：决定告警走哪条路（需求 §5.3）。
 *
 * <ul>
 *   <li>{@code HIGH} → 飞书实时推送</li>
 *   <li>{@code MEDIUM} → 进日报</li>
 *   <li>{@code LOW} → 只在 Web 上显示</li>
 * </ul>
 *
 * <p>把"不知道"标成 HIGH 的后果是：用户被大量低质量告警淹没，然后静音，
 * 之后真异常也看不见。这与 chatdata 里「算不出钱时不写 0」同一类判断。
 */
public enum Confidence {
    LOW,
    MEDIUM,
    HIGH;

    /** 两者取低。基线给的置信度与采样修正合并时用。 */
    public Confidence min(Confidence other) {
        return other == null || this.compareTo(other) <= 0 ? this : other;
    }
}
