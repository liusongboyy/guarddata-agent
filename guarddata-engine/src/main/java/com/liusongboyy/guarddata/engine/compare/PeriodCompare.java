package com.liusongboyy.guarddata.engine.compare;

import java.util.Locale;

/**
 * 环比 / 同比。**纯函数。**
 *
 * <h2>它不是一种"基线"，是一种"参照点"</h2>
 *
 * <p>MAD 基线回答"平时在这附近晃多少"，环比回答"和上一期比差了多少"。
 * 两者的失效场景不同：
 *
 * <ul>
 *   <li><b>MAD</b> 在序列有强趋势时会把每一步增长都报成异常
 *       （每天稳定涨 5%，z 值常年超标）</li>
 *   <li><b>环比</b> 在每周有固定节奏时会把每个周一都报成异常
 *       （周一本来就比周日多 3 倍，环比 +200% 是正常的）</li>
 * </ul>
 *
 * <p>所以它们是**并存**的判定方式，不是替换关系。本类只算"与参照点差多少"，
 * 差多少算异常仍由 {@link com.liusongboyy.guarddata.engine.detect.DetectionSpec}
 * 的阈值决定。
 */
public enum PeriodCompare {

    /**
     * 环比：与**上一期**比。
     *
     * <p>"上一期"是业务时间上的前一个周期（日粒度就是前一天）。
     * 周内节奏强的序列用它会在每周一误报——那时该用同比或 MAD。
     */
    MOM,

    /**
     * 同比：与**上一个完整周期**比。
     *
     * <p>日粒度指标同比到"上周同一天"（{@code -7 天}），
     * 月粒度指标同比到"去年同月"。这是唯一能消掉周内节奏的参照方式。
     */
    YOY;

    /**
     * 带符号的相对变化：{@code (current - reference) / |reference|}。
     *
     * <p>分母取绝对值：参照点为负时（如净亏损），变化方向仍按数值大小算，
     * 而不是被负号翻转。
     *
     * @return 变化率；参照点为 0 时返回 {@code NaN}（"无定义"而不是"无穷大"）
     */
    public static double relativeChange(double current, double reference) {
        if (!Double.isFinite(current) || !Double.isFinite(reference)) {
            return Double.NaN;
        }
        if (reference == 0) {
            // 0 → 100 的"变化率"是无穷大。报 Infinity 会让任何阈值比较都成立，
            // 于是"从零变成有"永远被报成异常——而它常常只是新业务上线
            return Double.NaN;
        }
        return (current - reference) / Math.abs(reference);
    }

    /**
     * 变化是否超过阈值。
     *
     * <p><strong>方向不敏感</strong>：涨 40% 与跌 40% 在"变化超过 30%"这条规则下
     * 同样触发。方向约束由 {@link com.liusongboyy.guarddata.engine.detect.Direction}
     * 另行表达——两者混在一起会让"只关心下跌"这类配置无法表达。
     *
     * @param threshold 相对阈值，如 0.3 表示 30%
     */
    public static boolean isDeviated(double current, double reference, double threshold) {
        double change = relativeChange(current, reference);
        if (Double.isNaN(change)) {
            return false;
        }
        return Math.abs(change) >= threshold;
    }

    public static PeriodCompare parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("比较方式不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "未知的比较方式：" + raw + "；可选 " + java.util.Arrays.toString(values()));
        }
    }

    /** 参照点相对当前业务时间的偏移天数。供 service 层取参照期数据。 */
    public int referenceOffsetDays() {
        return switch (this) {
            case MOM -> 1;
            // 日粒度的同比是"上周同一天"，不是"去年同一天"——
            // 一年前的数据在多数数仓里已经归档，而周节奏是最近且最强的干扰
            case YOY -> 7;
        };
    }
}
