package com.liusongboyy.guarddata.engine.attribution;

/**
 * 一个维度取值在两期的对比结果。
 *
 * <h2>为什么每个数字都要带出来</h2>
 *
 * <p>需求 F5.5：每条 finding 必须带 evidence（参与计算的数字 + 可追溯的来源）。
 * 只给一句"华东区贡献了 82% 的降幅"是无法核对的——用户无法判断这个 82%
 * 是算出来的还是编出来的。而把基期值、本期值、变化量、两期占比全给出来，
 * 他能拿计算器验一遍。
 *
 * @param value            取值，如"华东"
 * @param baseValue        基期的值
 * @param currentValue     本期的值
 * @param delta            {@code currentValue - baseValue}
 * @param baseShare        基期占比 {@code baseValue / baseTotal}
 * @param currentShare     本期占比 {@code currentValue / currentTotal}
 * @param explanationPower EP = {@code delta / totalDelta}，带符号
 * @param surprise         JS 散度：该取值的占比变化有多意外
 */
public record AttributedValue(
        String value,
        double baseValue,
        double currentValue,
        double delta,
        double baseShare,
        double currentShare,
        double explanationPower,
        double surprise
) {

    public AttributedValue {
        if (value == null) {
            value = "";
        }
    }

    /** 变化量相对于基期的比例。基期为 0 时返回 NaN。 */
    public double relativeChange() {
        return baseValue == 0 ? Double.NaN : delta / Math.abs(baseValue);
    }

    /**
     * 人话的一句话。
     *
     * <p>这是**进卡片的文字**，所以必须只含可以核对的事实——
     * 不含任何推断。
     */
    public String describe() {
        return "%s：%s → %s（%s%s，解释 %.0f%%）".formatted(
                value, fmt(baseValue), fmt(currentValue),
                delta >= 0 ? "+" : "", fmt(delta),
                explanationPower * 100);
    }

    private static String fmt(double v) {
        if (!Double.isFinite(v)) {
            return "-";
        }
        return Math.abs(v - Math.rint(v)) < 1e-9
                ? String.format(java.util.Locale.ROOT, "%.0f", v)
                : String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
