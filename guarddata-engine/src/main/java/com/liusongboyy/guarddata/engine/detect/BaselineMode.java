package com.liusongboyy.guarddata.engine.detect;

import java.util.Locale;

/**
 * 基线模式。对应 {@code gd_check.detect_json.mode}。
 *
 * <p>{@link #AUTO} 不是一种算法，是"按历史点数自己选"——降级阶梯见
 * feasibility §2.3。它存在的理由是：接入一张新表时没人知道该配哪种模式，
 * 而让人先选模式等于把算法细节推给用户。
 */
public enum BaselineMode {

    /** 自动选：按历史点数走降级阶梯。 */
    AUTO,

    /** 固定阈值：不算基线，直接与配置的上下限比。业务硬约束用它。 */
    FIXED,

    /** 按星期几分桶，桶内 median + MAD。要求 ≥ 2 个完整周周期。 */
    SEASONAL_MAD,

    /** 全局 median + MAD。要求 ≥ 8 点。 */
    MAD,

    /** 只给上一期值，不做 z 判定；只用于"相对上期大幅变化"这一条。 */
    NAIVE,

    /** 无历史，只记录不判定。 */
    NONE;

    /**
     * 从配置解析。未知取值拒绝而不回落 AUTO——
     * 回落会让配置写错的检查静默按"自动"运行，而人以为配的是固定阈值。
     */
    public static BaselineMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTO;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知基线模式：" + raw
                    + "；可选 " + java.util.Arrays.toString(values()));
        }
    }
}
