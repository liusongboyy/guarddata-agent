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
     * 环比：与**上一期**比。默认参照偏移 1 天。
     *
     * <p>周内节奏强的序列用它会在每周一误报——那时该用同比或 MAD。
     */
    MOM,

    /**
     * 同比：与**上一个完整周期**比。默认参照偏移 7 天（上周同一天）。
     *
     * <p>这是唯一能消掉周内节奏的参照方式。
     */
    YOY;

    /**
     * 自定义参照偏移的天数。
     *
     * <h2>为什么要能自定义</h2>
     *
     * <p>「环比」与「同比」只是两个最常见的默认值，真实的对比需求远不止这两个：
     *
     * <ul>
     *   <li>与 30 天前比（看月度趋势，而数据有周内节奏）</li>
     *   <li>与 364 天前比（去年同周的同一天，对齐了星期几）</li>
     *   <li>与 2 天前比（避开周末的"周一综合征"）</li>
     *   <li>与 14 天前比（双周节奏的指标）</li>
     * </ul>
     *
     * <p>硬编码 1 天 / 7 天会让上面这些场景无法表达，而它们都是真实需求。
     * 所以 {@code MOM}/{@code YOY} 保留为**命名预设**（前端选中后仍可改，
     * 界面上给了显式输入），自定义值由调用方另行传。
     */
    public static final int CUSTOM_MIN_DAYS = 1;
    public static final int CUSTOM_MAX_DAYS = 3650;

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

    /**
     * 默认参照偏移天数（预设值）。供界面预填，实际值由配置覆盖。
     *
     * <p>日粒度的同比是"上周同一天"（7 天），不是"去年同一天"——
     * 一年前的数据在多数数仓里已经归档，而周节奏是最近且最强的干扰。
     * 真要去年同周，配 364 天。
     */
    public int defaultOffsetDays() {
        return switch (this) {
            case MOM -> 1;
            case YOY -> 7;
        };
    }

    /**
     * 校验自定义偏移。
     *
     * <p>上界 3650（十年）：再大的偏移在数据保留期之外，配了也查不到，
     * 而"每天查一个空分区"会让检查永远 ERROR。与其让它跑，
     * 不如在保存时就拒绝。
     *
     * @throws IllegalArgumentException 超出范围
     */
    public static void validateOffset(int days) {
        if (days < CUSTOM_MIN_DAYS || days > CUSTOM_MAX_DAYS) {
            throw new IllegalArgumentException(
                    "参照偏移必须在 %d–%d 天之间，实际 %d——再大的偏移"
                            .formatted(CUSTOM_MIN_DAYS, CUSTOM_MAX_DAYS, days)
                            + "在数据保留期之外，配了也查不到，只会让检查每天 ERROR");
        }
    }
}
