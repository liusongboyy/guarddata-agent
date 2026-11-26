package com.liusongboyy.guarddata.engine.calibrate;

import com.liusongboyy.guarddata.engine.detect.Baseline;
import com.liusongboyy.guarddata.engine.detect.BaselineCalculator;
import com.liusongboyy.guarddata.engine.detect.BaselineSpec;
import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.detect.MetricEvaluator;
import com.liusongboyy.guarddata.engine.detect.MetricPoint;
import com.liusongboyy.guarddata.engine.detect.VerdictStatus;

import java.util.ArrayList;
import java.util.List;

/**
 * 阈值扫描：用同一批历史指标点，对不同 z 阈值重跑判定。**纯函数。**
 *
 * <h2>它回答什么问题</h2>
 *
 * <p>「把 z 阈值从 3.0 调到 3.5，会少报多少、会漏掉多少？」
 *
 * <p>没有它，任何基线算法调整都是**盲改**——改完只能等线上跑几天看有没有人抱怨。
 * 有了它，改完立刻能看到：在历史上，新阈值会触发几次。
 *
 * <h2>它怎么跑</h2>
 *
 * <p>对每个点 t：
 * <ol>
 *   <li>用 t **之前**的点算基线（严格早于，与线上判定同源）</li>
 *   <li>用给定的阈值判定 t</li>
 *   <li>记录是否触发</li>
 * </ol>
 *
 * <p><b>不查业务库</b>——全部输入来自指标点表。这是它与"线上重跑"的根本区别：
 * 校准不该再打一次数据库。
 *
 * <h2>为什么基线可以复用</h2>
 *
 * <p>基线不依赖 z 阈值（阈值只影响"偏离几倍算异常"），所以对一批点算出基线后，
 * 扫多个阈值可以**共用同一批基线**。这比"每个阈值重算一遍基线"快 N 倍，
 * 而结果完全一致。
 */
public final class CalibrationSweep {

    /** 默认扫描的阈值。与架构文档 §6 的流程一致。 */
    public static final List<Double> DEFAULT_THRESHOLDS =
            List.of(2.0, 2.5, 3.0, 3.5, 4.0);

    private CalibrationSweep() {
    }

    /**
     * 一个阈值下的结果。
     *
     * @param threshold  z 阈值
     * @param triggered  触发次数
     * @param evaluated  实际参与判定的点数（历史不足的点不计）
     * @param dates      触发的日期（供人工逐条标注真/假）
     * @param rate       触发率 = triggered / evaluated
     */
    public record ThresholdResult(
            double threshold,
            /** FAIL 数（z ≥ 阈值） */
            int triggered,
            /** WARN 数（z ≥ 阈值的一半）。见 {@link #describe()} 的说明 */
            int warnTriggered,
            int evaluated,
            List<Trigger> dates,
            double rate
    ) {
        public ThresholdResult {
            dates = dates == null ? List.of() : List.copyOf(dates);
        }

        /**
         * 给人看的一行。
         *
         * <h2>为什么要分开报 FAIL 与 WARN</h2>
         *
         * <p>判定有**两档**：z ≥ 阈值 → FAIL，z ≥ 阈值的一半 → WARN。
         * 只报合计会让人困惑——「z≥2.0 触发了 z=1.48 的点」看起来像 bug，
         * 而实际是那次判定走的 WARN 档。
         *
         * <p>调阈值时**真正要看的是 FAIL**：只有 FAIL 会进告警卡片。
         * WARN 是"留意一下"，不该被当成误报统计。
         */
        public String describe() {
            if (evaluated == 0) {
                return String.format(java.util.Locale.ROOT,
                        "z≥%.1f  无可用历史（0 点参与判定）", threshold);
            }
            return String.format(java.util.Locale.ROOT,
                    "z≥%.1f  FAIL %d 次 · WARN %d 次 / 共 %d 点（FAIL 率 %.1f%%）",
                    threshold, triggered, warnTriggered, evaluated,
                    evaluated == 0 ? 0 : (double) triggered / evaluated * 100);
        }
    }

    /**
     * 一次触发。
     *
     * @param ts      业务时间
     * @param value   当时的值
     * @param center  基线中心
     * @param z       实测 z 值（或比率偏离）
     * @param status  判定状态
     */
    public record Trigger(String ts, double value, double center, double z,
                          String status) {
    }

    /**
     * 扫描。
     *
     * @param points     指标点，**按时间升序**；可以乱序，内部排序
     * @param baseline   基线参数（与线上一致）
     * @param detection  原判定配置（取其方向、比率下限等；z 阈值会被覆盖）
     * @param thresholds 要扫的阈值
     */
    public static List<ThresholdResult> sweep(List<MetricPoint> points,
                                              BaselineSpec baseline,
                                              DetectionSpec detection,
                                              List<Double> thresholds) {
        if (points == null || points.isEmpty()) {
            return thresholds.stream()
                    .map(t -> new ThresholdResult(t, 0, 0, 0, List.of(), 0))
                    .toList();
        }

        List<MetricPoint> sorted = new ArrayList<>(points);
        sorted.sort(java.util.Comparator.comparing(MetricPoint::ts));

        // **基线只算一次。** 它不依赖 z 阈值，所以扫多个阈值可以共用
        List<Baseline> baselines = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            baselines.add(BaselineCalculator.compute(
                    sorted.subList(0, i), baseline, sorted.get(i).ts()));
        }

        List<ThresholdResult> out = new ArrayList<>(thresholds.size());
        for (double t : thresholds) {
            out.add(runAt(sorted, baselines, baseline, detection, t));
        }
        return List.copyOf(out);
    }

    private static ThresholdResult runAt(List<MetricPoint> points, List<Baseline> baselines,
                                         BaselineSpec baselineSpec, DetectionSpec base,
                                         double threshold) {
        // 只改 z 阈值，其余（方向、比率下限、采样容差）保持线上配置——
        // 校准的目的是回答"阈值该定多少"，不是重新设计判定规则
        DetectionSpec spec = withThreshold(base, threshold);

        int triggered = 0;
        int warnTriggered = 0;
        int evaluated = 0;
        List<Trigger> dates = new ArrayList<>();

        for (int i = 0; i < points.size(); i++) {
            Baseline b = baselines.get(i);
            if (!b.judgeable()) {
                // 历史不足：线上会判 OBSERVING，不参与"触发率"的分母。
                // 把它算进分母会稀释触发率，让阈值看起来比实际更宽松
                continue;
            }
            evaluated++;

            // **传原始 baseline spec**，不是重新构造：MetricEvaluator 内部会
            // 按指标量纲收口（forKind），而这里传 default 会丢掉调用方的配置
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    new MetricEvaluator.Request(
                            points.get(i).value(), points.subList(0, i),
                            baselineSpec, spec, false, null, points.get(i).ts()));

            if (r.verdict().status().alerts()) {
                if (r.verdict().status() == VerdictStatus.FAIL) {
                    triggered++;
                } else {
                    warnTriggered++;
                }
                // 用 **evaluator 内部算出的 baseline**，不是外层那个。
                //
                // 外层那份只用于判断"能不能判"（judgeable）；而判定用的是
                // evaluator 按 forKind 收口后的基线。两者在比率类指标上
                // 会不同（容差下限不一样），混用会让"触发清单里的中心"
                // 与"判定用的中心"对不上——实测踩到：z=1.481 被列在 z≥2.0 的触发里
                Baseline used = r.baseline();
                dates.add(new Trigger(
                        points.get(i).ts().toLocalDate().toString(),
                        points.get(i).value(),
                        used.center(),
                        r.verdict().score(),
                        r.verdict().status().name()));
            }
        }

        // rate 只算 FAIL：那才是"会打扰人"的次数
        double rate = evaluated == 0 ? 0 : (double) triggered / evaluated;
        return new ThresholdResult(threshold, triggered, warnTriggered, evaluated, dates, rate);
    }

    /**
     * 复制一份判定配置，只换 z 阈值。
     *
     * <p>采样阈值同步调整：它必须 ≥ 全量阈值（{@code DetectionSpec} 的构造器会校验），
     * 而校准跑的是全量数据，两者取同值最简单也最不容易出错。
     */
    static DetectionSpec withThreshold(DetectionSpec base, double threshold) {
        return new DetectionSpec(
                base.direction(),
                threshold,
                // 采样阈值跟着走：单独调整它属于另一件事（采样偏差验证），
                // 混在一起会让"这个阈值的结果"说不清是全量还是采样的
                threshold,
                // WARN 阈值按比例缩放：原来 WARN 是 FAIL 的 0.5 倍，缩放后仍是
                base.zThresholdWarn() <= 0 ? threshold / 2 : threshold * 0.5,
                base.kind(),
                base.lowRatioFloor(),
                base.sampledMinDeviation(),
                base.sampledRatioToleranceFactor(),
                base.naiveChangeThreshold(),
                base.fixedUpper(),
                base.fixedLower(),
                base.periodCompare(),
                base.periodChangeThreshold(),
                base.periodOffsetDays());
    }
}
