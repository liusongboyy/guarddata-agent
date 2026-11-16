package com.liusongboyy.guarddata.engine.detect;

import java.util.Locale;

/**
 * 偏离方向：哪一侧才算异常。
 *
 * <p>这不是细节：行数只关心**下跌**（涨十倍可能是促销，不是故障），
 * 而空值率只关心**上涨**。两侧都报会让一半的告警变成噪音，
 * 而噪音的直接后果是用户静音（见 GLOSSARY「冷却期」）。
 */
public enum Direction {
    /** 双侧：偏离越大越异常，与方向无关。 */
    TWO_SIDED,
    /** 只看上侧：值变大算异常。空值率、错误率用它。 */
    UPPER,
    /** 只看下侧：值变小算异常。行数、唯一值数用它。 */
    LOWER;

    /**
     * 给定带符号的偏离，这条方向是否关心。
     *
     * @param signedDelta 当前值 − 中心值。正数表示变大
     */
    public boolean caresAbout(double signedDelta) {
        return switch (this) {
            case TWO_SIDED -> true;
            case UPPER -> signedDelta > 0;
            case LOWER -> signedDelta < 0;
        };
    }

    public static Direction parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return TWO_SIDED;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知偏离方向：" + raw);
        }
    }
}
