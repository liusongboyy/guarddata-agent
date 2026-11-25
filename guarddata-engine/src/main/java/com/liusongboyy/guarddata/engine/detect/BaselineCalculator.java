package com.liusongboyy.guarddata.engine.detect;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 算基线。**纯函数，无状态。**
 *
 * <h2>算法：分桶 + median + MAD</h2>
 *
 * <pre>
 * ① 按星期几分桶（日粒度）
 * ② 桶内算 median 与 MAD
 * ③ σ̂ = 1.4826 × MAD          ← 正态一致性常数
 * ④ z = |x − median| / σ̂
 * </pre>
 *
 * <p>选它的理由不是最准，是**能在只有几周历史时工作，且每个参数都能向业务解释**
 * （feasibility §2.2）。
 *
 * <h2>三个必须写进代码的坑（feasibility §2.2）</h2>
 *
 * <h3>1. MAD 可能为 0</h3>
 *
 * <p>序列完全稳定时（三个月每天都是 100000 行）MAD = 0，除法直接炸。
 * 兜底用 {@code max(1.4826×MAD, |median|×minRelativeTolerance, absoluteFloor)}，
 * 且**必须记录用了兜底**（{@link Baseline#toleranceApplied}）——
 * 否则它会变成一种没人知道的"放宽灵敏度"，而症状是"这条检查从来不报"。
 *
 * <h3>2. 不能用普通 z-score</h3>
 *
 * <p>一个极端离群值会把均值与标准差一起抬高，把后续真正的异常掩盖掉
 * （masking effect）。MAD 的崩溃点约 50%，均值/标准差是 0%。
 *
 * <h3>3. 必须分桶</h3>
 *
 * <p>周一与周六的行数天然不同，全局基线下每个周一都是异常。
 *
 * <h2>历史点必须严格早于目标时间</h2>
 *
 * <p>目标时间点自己不能进历史——那等于让它给自己算基线，异常永远发现不了。
 * 未来点也不能进：补跑历史分区时库里可能有更晚的点，拿它算基线是穿越。
 */
public final class BaselineCalculator {

    /** 正态一致性常数：σ ≈ 1.4826 × MAD（对正态分布）。 */
    private static final double MAD_TO_SIGMA = 1.4826;

    private BaselineCalculator() {
    }

    /**
     * 算基线。
     *
     * @param history 历史指标点。**可以乱序**，内部按时间排序；
     *                严格早于 {@code target} 的点才参与
     * @param spec    配置
     * @param target  要判定的业务时间
     * @throws IllegalArgumentException 参数为 null 时 —— 返回 NONE 会把调用方的 bug
     *                                  伪装成"历史不足"，症状是永远 OBSERVING
     */
    public static Baseline compute(List<MetricPoint> history, BaselineSpec spec,
                                   LocalDateTime target) {
        if (history == null) {
            throw new IllegalArgumentException("历史点列表不能为 null（空列表表示没有历史）");
        }
        if (spec == null) {
            throw new IllegalArgumentException("基线配置不能为空");
        }
        if (target == null) {
            throw new IllegalArgumentException("目标时间不能为空");
        }

        if (spec.mode() == BaselineMode.FIXED) {
            return fixedBaseline(spec);
        }

        List<MetricPoint> usable = filterHistory(history, spec, target);
        if (usable.isEmpty()) {
            return new Baseline(BaselineMode.NONE, Double.NaN, Double.NaN, 0, false, null,
                    Confidence.LOW, spec.minRelativeTolerance(), false,
                    "基线积累中 (0/" + spec.minHistoryForMad() + ")");
        }

        BaselineMode chosen = chooseMode(spec, usable, target);

        return switch (chosen) {
            case NONE -> new Baseline(BaselineMode.NONE, Double.NaN, Double.NaN, 0,
                    false, null, Confidence.LOW, spec.minRelativeTolerance(), false,
                    "基线积累中");
            case NAIVE -> naiveBaseline(usable, spec);
            case FIXED -> fixedBaseline(spec);
            case SEASONAL_MAD -> seasonalBaseline(usable, spec, target);
            case MAD -> globalMadBaseline(usable, spec);
            case AUTO -> throw new IllegalStateException(
                    "AUTO 不该出现在这里，chooseMode 必须解析成具体模式");
        };
    }

    /**
     * 过滤出可用于基线的历史点。
     *
     * <p>三条同时成立：
     * <ol>
     *   <li>业务时间严格早于目标时间</li>
     *   <li>采样状态与当期一致——全量当期只拿全量历史，
     *       采样当期只拿比例相近（±0.1）的历史（ADR-0003 风险 1）</li>
     *   <li>值有限</li>
     * </ol>
     */
    static List<MetricPoint> filterHistory(List<MetricPoint> history, BaselineSpec spec,
                                           LocalDateTime target) {
        Double currentRatio = spec.currentSampleRatio();
        List<MetricPoint> out = new ArrayList<>(history.size());
        for (MetricPoint p : history) {
            if (p == null || !p.ts().isBefore(target)) {
                continue;
            }
            if (!p.sameSampleAs(currentRatio)) {
                continue;
            }
            out.add(p);
        }
        // 按时间升序。NAIVE 要取"时间上最后一点"，依赖这个顺序
        out.sort(Comparator.comparing(MetricPoint::ts));
        return out;
    }

    /**
     * 降级阶梯（feasibility §2.3）。
     *
     * <table>
     *   <tr><th>历史点数</th><th>模式</th></tr>
     *   <tr><td>0</td><td>NONE</td></tr>
     *   <tr><td>1–7</td><td>NAIVE</td></tr>
     *   <tr><td>8 起</td><td>MAD</td></tr>
     *   <tr><td>≥ 28 且能凑满 2 个完整周周期</td><td>SEASONAL_MAD</td></tr>
     * </table>
     *
     * <p>分桶还有一个额外条件：**目标桶内点数 ≥ minBucketSize**。
     * 不够时退回全局 MAD——拿 2 个点算 median/MAD 得到的 σ 会让任何微小变化都变成异常。
     */
    static BaselineMode chooseMode(BaselineSpec spec, List<MetricPoint> usable,
                                   LocalDateTime target) {
        if (spec.mode() != BaselineMode.AUTO) {
            // 显式指定时也要守住前提：点数不够就降级，而不是硬算
            return degradeIfInsufficient(spec.mode(), usable, spec, target);
        }

        int n = usable.size();
        if (n == 0) {
            return BaselineMode.NONE;
        }
        if (n < spec.minHistoryForMad()) {
            return BaselineMode.NAIVE;
        }
        if (spec.seasonality() == Seasonality.DAILY
                && n >= MIN_POINTS_FOR_SEASONAL
                && bucketSize(usable, target) >= spec.minBucketSize()) {
            return BaselineMode.SEASONAL_MAD;
        }
        return BaselineMode.MAD;
    }

    private static BaselineMode degradeIfInsufficient(BaselineMode requested,
                                                      List<MetricPoint> usable,
                                                      BaselineSpec spec,
                                                      LocalDateTime target) {
        return switch (requested) {
            case SEASONAL_MAD -> {
                boolean enough = usable.size() >= MIN_POINTS_FOR_SEASONAL
                        && bucketSize(usable, target) >= spec.minBucketSize();
                yield enough ? BaselineMode.SEASONAL_MAD
                        : (usable.size() >= spec.minHistoryForMad()
                        ? BaselineMode.MAD : BaselineMode.NAIVE);
            }
            case MAD -> usable.size() >= spec.minHistoryForMad()
                    ? BaselineMode.MAD : BaselineMode.NAIVE;
            default -> requested;
        };
    }

    /**
     * 分桶所需的最少历史点数。
     *
     * <p>architecture §5.1：「历史 ≥ 2 个完整周周期（28 点）」。
     * 28 点是 4 周，而 4 周里每个星期几恰好出现 4 次——这与
     * {@code minBucketSize=4} 是同一个数字的两种说法，不是巧合：
     * 少于 4 周时桶内不足 4 点，median/MAD 不可信。
     */
    static final int MIN_POINTS_FOR_SEASONAL = 28;

    /** 目标时间落在哪个桶（星期几 1-7）。 */
    static int bucketKeyOf(LocalDateTime ts) {
        return ts.getDayOfWeek().getValue();
    }

    /** 与目标同桶的历史点数。 */
    static int bucketSize(List<MetricPoint> usable, LocalDateTime target) {
        int key = bucketKeyOf(target);
        int n = 0;
        for (MetricPoint p : usable) {
            if (bucketKeyOf(p.ts()) == key) {
                n++;
            }
        }
        return n;
    }

    /** 只保留与目标同桶的点。 */
    static List<MetricPoint> bucketOf(List<MetricPoint> usable, LocalDateTime target) {
        int key = bucketKeyOf(target);
        List<MetricPoint> out = new ArrayList<>();
        for (MetricPoint p : usable) {
            if (bucketKeyOf(p.ts()) == key) {
                out.add(p);
            }
        }
        return out;
    }

    private static Baseline seasonalBaseline(List<MetricPoint> usable, BaselineSpec spec,
                                             LocalDateTime target) {
        List<MetricPoint> bucket = bucketOf(usable, target);
        Baseline base = madBaseline(bucket, usable.size(), spec, true,
                bucketKeyOf(target));
        // 分桶时 historySize 报的应是桶内点数，否则 UI 上的"28 个历史点"
        // 会让人以为是全局 28 点、却按 4 点在判
        return new Baseline(base.mode(), base.center(), base.sigma(), bucket.size(),
                true, bucketKeyOf(target), base.confidence(), base.minRelativeTolerance(),
                base.toleranceApplied(), base.note());
    }

    private static Baseline globalMadBaseline(List<MetricPoint> usable, BaselineSpec spec) {
        return madBaseline(usable, usable.size(), spec, false, null);
    }

    /**
     * median + MAD。
     *
     * @param points     参与计算的点
     * @param totalUsable 过滤后的总点数，用于置信度（采样修正时按总量算）
     */
    private static Baseline madBaseline(List<MetricPoint> points, int totalUsable,
                                        BaselineSpec spec, boolean bucketed, Integer bucketKey) {
        double[] xs = points.stream().mapToDouble(MetricPoint::value).toArray();
        double center = median(xs);
        double mad = medianAbsDeviation(xs, center);

        boolean toleranceApplied = false;
        double sigma;
        String note;

        if (mad == 0.0) {
            // 完全稳定的序列。取 max(相对容差, 绝对下限)。
            //
            // **绝对下限必须按量纲给**：它是一个固定数（默认 1.0），
            // 对"每天几十万行"合适，对空值率（0~1 的小数）就荒唐了——
            // 1.0 的容差覆盖整个可能取值区间，于是任何值都判 PASS。
            //
            // 实测踩到：`pay_amount` 的空值率从 0% 涨到 14%，判定却是 PASS。
            // 症状是"这条检查从来不报"，而它看起来像"数据一直健康"——
            // 这正是本项目最忌讳的失败形态。
            //
            // 所以传入的 spec 里已经按指标类型调好了 absoluteFloor
            // （见 {@code BaselineSpec#forKind}）。这里只管取大。
            double relative = Math.abs(center) * spec.minRelativeTolerance();
            sigma = Math.max(relative, spec.absoluteFloor());
            toleranceApplied = true;
            note = "基线零波动，已用最小容差 " + format(sigma);
        } else {
            sigma = MAD_TO_SIGMA * mad;
            note = "";
        }

        // 置信度（需求 §5.3）：靠历史长度，采样模式封顶 MEDIUM
        Confidence confidence = confidenceOf(totalUsable);
        if (spec.currentSampleRatio() != null) {
            confidence = confidence.min(Confidence.MEDIUM);
        }

        return new Baseline(bucketed ? BaselineMode.SEASONAL_MAD : BaselineMode.MAD,
                center, sigma, points.size(), bucketed, bucketKey, confidence,
                spec.minRelativeTolerance(), toleranceApplied, note);
    }

    /**
     * 置信度阶梯（需求 §5.3）。
     *
     * <p>≥14 HIGH / 8–13 MEDIUM / &lt;8 LOW。
     */
    static Confidence confidenceOf(int historySize) {
        if (historySize >= 14) {
            return Confidence.HIGH;
        }
        if (historySize >= 8) {
            return Confidence.MEDIUM;
        }
        return Confidence.LOW;
    }

    /**
     * NAIVE：只给上一期的值。
     *
     * <p>不做 z 判定——1–7 个点算出的 σ 不可信。它的用处只有一个：
     * {@link VerdictEvaluator} 拿它算"相对上一期是否大幅变化"。
     */
    private static Baseline naiveBaseline(List<MetricPoint> usable, BaselineSpec spec) {
        MetricPoint last = usable.get(usable.size() - 1);
        return new Baseline(BaselineMode.NAIVE, last.value(), Double.NaN, usable.size(),
                false, null, Confidence.LOW, spec.minRelativeTolerance(), false,
                "基线不足（" + usable.size() + "/" + spec.minHistoryForMad()
                        + "），只与上一期比");
    }

    private static Baseline fixedBaseline(BaselineSpec spec) {
        // 固定阈值不需要历史，也就没有中心值
        return new Baseline(BaselineMode.FIXED, Double.NaN, Double.NaN, 0, false, null,
                Confidence.LOW, spec.minRelativeTolerance(), false, "固定阈值");
    }

    /** 中位数。偶数个时取中间两个的均值。 */
    static double median(double[] xs) {
        double[] sorted = xs.clone();
        java.util.Arrays.sort(sorted);
        int n = sorted.length;
        if (n == 0) {
            return Double.NaN;
        }
        if (n % 2 == 1) {
            return sorted[n / 2];
        }
        return (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0;
    }

    /** 中位数绝对偏差 {@code median(|x_i − median|)}。 */
    static double medianAbsDeviation(double[] xs, double center) {
        if (xs.length == 0) {
            return Double.NaN;
        }
        double[] deviations = new double[xs.length];
        for (int i = 0; i < xs.length; i++) {
            deviations[i] = Math.abs(xs[i] - center);
        }
        return median(deviations);
    }

    private static String format(double v) {
        return String.format(java.util.Locale.ROOT, "%.6g", v);
    }
}
