package com.liusongboyy.guarddata.engine.detect;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 采集值 + 历史 → 基线 + 判定。**纯函数。**
 *
 * <h2>为什么把这一步也放进 engine</h2>
 *
 * <p>它是「给定事实算出结论」的全部逻辑，而这正是 M5 的 Calibrate CLI 要重放的东西：
 * 拿历史上的指标点、换个阈值、再算一遍看误报。如果这段编排散在 service 里
 * （读库、调 engine、写库混在一起），CLI 就没法复用——而 CLI 是
 * 「改了阈值会怎样」唯一能回答的地方。
 *
 * <p>所以历史点是入参，不是从库里查的。
 *
 * <h2>顺序：先算基线，再判定</h2>
 *
 * <p>即使判定结果不需要基线（如执行失败），基线也要算出来落库——
 * 下一次检查要用它，"上次为什么没报"也要能回答。
 * 唯一的例外是执行失败：那时没有当前值，但历史仍在，基线照算不误。
 */
public final class MetricEvaluator {

    private MetricEvaluator() {
    }

    /**
     * 一次评估的输入。
     *
     * @param current 当前采集值；执行失败时为 {@code null}
     * @param history 历史指标点（**不含当期**）
     * @param baselineSpec 基线配置
     * @param detectionSpec 判定配置
     * @param sampled 当期是否采样
     * @param failure 执行失败原因；非 null 即视为执行失败
     * @param targetTime 要判定的业务时间
     * @param referenceValue 环比/同比的参照期的值；没有参照数据时为 null
     */
    public record Request(Double current, List<MetricPoint> history,
                          BaselineSpec baselineSpec, DetectionSpec detectionSpec,
                          boolean sampled, String failure, LocalDateTime targetTime,
                          Double referenceValue) {

        /** 不带参照值的构造（兼容原调用点）。 */
        public Request(Double current, List<MetricPoint> history,
                       BaselineSpec baselineSpec, DetectionSpec detectionSpec,
                       boolean sampled, String failure, LocalDateTime targetTime) {
            this(current, history, baselineSpec, detectionSpec, sampled, failure,
                    targetTime, null);
        }
            

        public Request {
            if (history == null) {
                // 传 null 与传空列表的语义必须分开：空列表是"确实没有历史"，
                // null 是调用方忘了查。混同会让"忘了查历史"表现为"新表冷启动"，
                // 而后者是正常状态，没人会去查
                throw new IllegalArgumentException("历史点列表不能为 null（空列表表示没有历史）");
            }
            if (baselineSpec == null) {
                throw new IllegalArgumentException("基线配置不能为空");
            }
            if (detectionSpec == null) {
                throw new IllegalArgumentException("判定配置不能为空");
            }
            if (targetTime == null) {
                throw new IllegalArgumentException("目标时间不能为空");
            }
        }
    }

    /**
     * 一次评估的结果。
     *
     * @param baseline 算出来的基线（始终非 null，NONE 模式也是一个基线对象）
     * @param verdict  判定
     */
    public record Result(Baseline baseline, Verdict verdict) {
    }

    /**
     * 评估。
     *
     * @throws IllegalArgumentException 请求为 null 或字段不合法
     */
    public static Result evaluate(Request req) {
        if (req == null) {
            throw new IllegalArgumentException("评估请求不能为空");
        }

        // 基线先算：即使执行失败，落库时也要有"上次基线是什么"可查。
        //
        // **spec 按指标量纲收口**：比率类（空值率 0~1）与计数类（行数上万）
        // 的取值范围差几个数量级，而 absoluteFloor 是同一个固定数。
        // 不收口的话，0% 基线 + 1.0 的下限会让"14% 的空值率"判 PASS，
        // 而症状是"这条检查从来不报"——见 BaselineSpec#forKind。
        BaselineSpec spec = req.baselineSpec().forKind(req.detectionSpec().kind());
        Baseline baseline = BaselineCalculator.compute(req.history(), spec,
                req.targetTime());

        Verdict verdict = VerdictEvaluator.evaluate(req.current(), baseline,
                req.detectionSpec(), req.sampled(), req.failure(), baseline.mode(),
                req.referenceValue());

        return new Result(baseline, verdict);
    }
}
