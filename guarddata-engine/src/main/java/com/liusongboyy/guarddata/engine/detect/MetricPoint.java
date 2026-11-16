package com.liusongboyy.guarddata.engine.detect;

import java.time.LocalDateTime;

/**
 * 一个指标点：某个业务时间上某条检查的一次取值。
 *
 * <h2>时间戳是业务时间，不是采集时间</h2>
 *
 * <p>补跑昨天分区时两者相差一天以上，而 {@code gd_metric_point} 的唯一键是
 * {@code (check_id, ts)}（业务时间）。用采集时间做键会让补跑**追加**而不是覆盖，
 * 重复点会污染基线——错误方向是"基线偏宽、异常漏报"，不会报错，只会慢慢失灵。
 *
 * <h2>采样必须同时带比例</h2>
 *
 * <p>ADR-0003 风险 1：{@code COUNT(DISTINCT)} 在采样上系统性偏低。
 * 若允许 {@code sampled=true} 而比例为 null，基线就无法知道该拿哪批历史来比，
 * 于是拿全量历史去比采样当期——数字会系统性偏低，而看起来只是"用了采样"。
 * 所以这两件事在构造期绑死，不允许只出现一半。
 *
 * @param value       指标值
 * @param ts          业务时间（被检查的数据时间）
 * @param sampled     是否基于采样。与 {@code sampleRatio} 必须同时成立或同时不成立
 * @param sampleRatio 采样比例，如 {@code 0.01} 表示 1%；全量时为 null
 */
public record MetricPoint(double value, LocalDateTime ts, boolean sampled, Double sampleRatio) {

    public MetricPoint {
        if (ts == null) {
            throw new IllegalArgumentException("指标点的业务时间不能为空——" + "它是补跑覆盖的唯一依据");
        }
        if (sampled) {
            if (sampleRatio == null) {
                throw new IllegalArgumentException(
                        "采样点必须带采样比例：否则基线无法判断该拿哪批历史来比");
            }
            if (sampleRatio <= 0 || sampleRatio >= 1) {
                throw new IllegalArgumentException(
                        "采样比例必须落在 (0,1) 之间，实际 " + sampleRatio + "；全量请用 sampled=false");
            }
        } else if (sampleRatio != null) {
            throw new IllegalArgumentException(
                    "全量点不能带采样比例（" + sampleRatio + "）：两者自相矛盾，会让过滤逻辑两条分支同时命中");
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("指标值必须是有限数，实际 " + value
                    + "。NaN/Infinity 会让基线与判定全部失效，而 UI 上表现为一条乱线");
        }
    }

    /** 全量点。 */
    public static MetricPoint full(double value, LocalDateTime ts) {
        return new MetricPoint(value, ts, false, null);
    }

    /** 采样点。 */
    public static MetricPoint sampled(double value, LocalDateTime ts, double ratio) {
        return new MetricPoint(value, ts, true, ratio);
    }

    /** 采样比例是否与给定比例足够接近（ADR-0003 的 ±0.1 判据）。 */
    boolean sameSampleAs(Double otherRatio) {
        if (!sampled) {
            return otherRatio == null;
        }
        if (otherRatio == null) {
            return false;
        }
        return Math.abs(sampleRatio - otherRatio) <= SAMPLE_RATIO_TOLERANCE;
    }

    /**
     * 采样比例相近的容差。
     *
     * <p>ADR-0003 给的 0.1。取样比例在 1% 上下浮动（例如实际扫到 0.97%）
     * 不该被当成"另一批样本"——那会让每期都凑不够历史点。
     */
    static final double SAMPLE_RATIO_TOLERANCE = 0.1;
}
