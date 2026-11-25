package com.liusongboyy.guarddata.engine.hypothesis;

import java.util.List;

/**
 * 一条可能原因。
 *
 * @param text            人话结论
 * @param tier            证据强度分档
 * @param evidenceRefs    支撑它的事实（Finding 的 statement，用于界面展开）
 * @param rejectedReason  未通过校验时的原因；通过时为 null
 */
public record Hypothesis(
        String text,
        Tier tier,
        List<String> evidenceRefs,
        String rejectedReason
) {

    public Hypothesis {
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }

    /**
     * 证据强度。
     *
     * <h2>为什么只有 SUPPORTED 进告警卡片</h2>
     *
     * <p>「待验证」的假设一旦进了默认摘要，用户就分不清哪些是系统算出来的、
     * 哪些是猜的。而这个产品的全部价值建立在"每个数字都能溯源"之上——
     * 一条猜测混进默认视图，就等于给整套结论的可信度打折。
     *
     * <p>详情页仍然能看到全部三档，但那是用户**主动展开**的。
     */
    public enum Tier {
        /** finding 的 evidence 能直接支撑。可以进告警卡片。 */
        SUPPORTED,
        /** 由模型补充推理，没有直接证据。只进详情页。 */
        UNVERIFIED,
        /** 模型自己声明证据不足。单独展示，提醒人去补数据。 */
        INSUFFICIENT
    }

    public boolean accepted() {
        return rejectedReason == null;
    }

    /** 能否进飞书卡片。 */
    public boolean cardEligible() {
        return accepted() && tier == Tier.SUPPORTED;
    }

    /** 被拒时保留文字用于排查，但界面不该显示它当作结论。 */
    public static Hypothesis rejected(String text, String reason) {
        return new Hypothesis(text, Tier.UNVERIFIED, List.of(), reason);
    }

    /** 行内标签。 */
    public String tierLabel() {
        return switch (tier) {
            case SUPPORTED -> "有证据支持";
            case UNVERIFIED -> "待验证";
            case INSUFFICIENT -> "证据不足";
        };
    }
}
