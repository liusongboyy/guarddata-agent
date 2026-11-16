package com.liusongboyy.guarddata.engine.detect;

/**
 * 算出来的基线：期望值 + 容差 + 它是怎么算的。
 *
 * <h2>为什么要把 {@code note} 与 {@code toleranceApplied} 带上</h2>
 *
 * <p>需求 §5.2 要求基线视图（F8.4）能回答"这条基线是怎么算的"。
 * 一个只显示 {@code z=-6.2} 而不显示基带、不说明"历史用了几个点、
 * 是否分桶、有没有用容差兜底"的页面，无法让人判断这 6.2 是合理的
 * 还是算法有问题。用户不信这条告警，就会去手工核对——那么监控就没省任何事。
 *
 * <h2>{@code center} 用 NaN 而不是 0 表示"没有"</h2>
 *
 * <p>0 会被 UI 画成一条实线，看起来像"期望值是 0"；NaN 画不出线，
 * 与"NONE 模式没有基线"这个事实一致。用 0 也会让下游的
 * {@code deviation = (current - center) / center} 直接除零。
 *
 * @param mode            实际用了哪种模式（AUTO 会被解析成具体模式）
 * @param center          期望值；NONE 模式为 NaN
 * @param sigma           稳健标准差（1.4826 × MAD）或兜底容差；NONE 模式为 NaN
 * @param historySize     实际参与计算的历史点数（分桶后）
 * @param bucketed        是否按周期分桶
 * @param bucketKey       分桶键（日粒度 = 星期几 1-7）；未分桶为 null
 * @param confidence      置信度
 * @param minRelativeTolerance 生效的最小相对容差（记录用，便于复现）
 * @param toleranceApplied 是否用了 MAD=0 的兜底容差。**UI 必须显示**
 * @param note            人话说明，直接展示
 */
public record Baseline(
        BaselineMode mode,
        double center,
        double sigma,
        int historySize,
        boolean bucketed,
        Integer bucketKey,
        Confidence confidence,
        double minRelativeTolerance,
        boolean toleranceApplied,
        String note
) {

    public Baseline {
        if (mode == null) {
            throw new IllegalArgumentException("基线模式不能为空");
        }
        if (confidence == null) {
            confidence = Confidence.LOW;
        }
        if (note == null) {
            note = "";
        }
    }

    /** 有可用的中心值与容差，能参与判定。 */
    public boolean judgeable() {
        return switch (mode) {
            case NONE, NAIVE -> false;
            case FIXED, MAD, SEASONAL_MAD -> true;
            // AUTO 不该出现在结果里——compute 会把它解析成具体模式
            case AUTO -> false;
        };
    }

    /** 供 UI 一行显示。 */
    public String describe() {
        if (mode == BaselineMode.NONE) {
            return note.isBlank() ? "无历史" : note;
        }
        if (mode == BaselineMode.FIXED) {
            return "固定阈值";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("中心 ").append(round(center)).append(" ± ").append(round(sigma));
        sb.append("（").append(historySize).append(" 个历史点");
        if (bucketed && bucketKey != null) {
            sb.append("，按星期").append(bucketKey).append("分桶");
        }
        sb.append("）");
        if (toleranceApplied) {
            sb.append("；").append(note);
        }
        return sb.toString();
    }

    private static String round(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return "-";
        }
        return String.format(java.util.Locale.ROOT, "%.4g", v);
    }
}
