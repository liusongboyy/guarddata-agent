package com.liusongboyy.guarddata.engine.detect;

/**
 * 判定：当前值 vs 基线，得出五状态之一。**纯函数，无状态。**
 *
 * <h2>判定顺序不可调换（architecture §5.2）</h2>
 *
 * <pre>
 * 0. 执行是否成功？       → 否则 ERROR（不产生指标点）
 * 1. 基线是否可判？       → 否则 OBSERVING（含 NONE 与 NAIVE）
 * 2. 采样且低比率？       → 否则 SKIP_RECORD_ONLY（标注，不判定）
 * 3. 固定阈值（若配了）   → 触发即 FAIL/WARN，不再往下
 * 4. 动态基线 z           → 触发即 FAIL/WARN
 * 5. NAIVE 相对上期       → 变化超阈值即 FAIL/WARN
 * 6. 全部未触发           → PASS
 * </pre>
 *
 * <p>为什么固定阈值排在动态基线之前：它是**业务硬约束**（空值率必须为 0）。
 * 动态基线在前会让"平时也这样"掩盖掉真正的硬性违规——
 * 序列常年有 0.1% 空值时，z 会说"很正常"，但业务说不行。
 *
 * <h2>为什么执行检查排在最前</h2>
 *
 * <p>{@code ERROR} 被当成 {@code PASS} 是本项目最严重的失败形态：
 * 监控静默失效看起来像数据健康。而 {@code ERROR} 被当成 {@code OBSERVING}
 * 同样糟——用户以为还在攒基线，实际是连不上库。
 *
 * <h2>置信度与采样</h2>
 *
 * <p>采样基线的置信度已经由 {@link BaselineCalculator} 封顶为 MEDIUM；
 * 这里再封一次是因为调用方可能传进来一个手造的 HIGH 基线（如单测、回放）。
 */
public final class VerdictEvaluator {

    private VerdictEvaluator() {
    }

    /**
     * 执行失败。**不产生指标点**，且置信度固定 LOW——
     * 它会告警（措辞是「监控失效」），但不该走实时推送。
     *
     * @param reason 失败原因，进 triggeredBy
     */
    public static Verdict executionFailed(String reason, DetectionSpec spec) {
        String why = reason == null || reason.isBlank() ? "检查执行失败" : reason;
        return new Verdict(VerdictStatus.ERROR, Double.NaN, "z", Double.NaN,
                "执行失败：" + why, Confidence.LOW);
    }

    /**
     * 判定。
     *
     * @param current  当前值；执行失败时为 null
     * @param baseline 基线
     * @param spec     判定配置
     * @param sampled  当期是否采样
     * @param failure  执行失败原因；非 null 即视为执行失败
     * @param mode     实际使用的基线模式（从 {@link Baseline#mode()} 取，
     *                 单独传是为了让调用点显式，避免误传 AUTO）
     */
    public static Verdict evaluate(Double current, Baseline baseline, DetectionSpec spec,
                                   boolean sampled, String failure, BaselineMode mode) {
        return evaluate(current, baseline, spec, sampled, failure, mode, null);
    }

    /**
     * 判定（带期间参照值）。
     *
     * @param referenceValue 环比/同比的参照期的值；没有参照数据时 {@code null}
     */
    public static Verdict evaluate(Double current, Baseline baseline, DetectionSpec spec,
                                   boolean sampled, String failure, BaselineMode mode,
                                   Double referenceValue) {
        if (spec == null) {
            throw new IllegalArgumentException("判定配置不能为空");
        }
        if (baseline == null) {
            throw new IllegalArgumentException("基线不能为空——无历史请传 NONE 模式的基线");
        }
        if (mode == null) {
            throw new IllegalArgumentException("基线模式不能为空");
        }

        // 0. 执行失败优先于一切
        if (failure != null || current == null) {
            return executionFailed(failure, spec);
        }
        if (!Double.isFinite(current)) {
            // NaN/Infinity 是上游算错了，不是数据异常
            return executionFailed("指标值不是有限数：" + current, spec);
        }

        // 1. 固定阈值（业务硬约束）
        //
        // **排在基线可判性之前**：它是业务硬约束（空值率必须为 0），
        // 不需要任何历史。「没有历史所以不判定」会让一条永远该报警的检查
        // 在头两周静默——而那正是最该发现问题的时期。
        Verdict fixed = fixedThreshold(current, baseline, spec, sampled);
        if (fixed != null) {
            return fixed;
        }

        // 2. 环比 / 同比
        //
        // **同样排在基线可判性之前**：它只依赖"参照期那一期"的数据，
        // 不依赖 ≥8 个历史点。新接入的表当天就能做环比——
        // 这是它相对 MAD 基线的核心价值。
        //
        // （这是实现时踩到的坑：最初它排在 OBSERVING 之后，
        // 结果新表头两周所有环比检查都报"基线积累中"，等于配了没用。）
        Verdict period = periodCompare(current, referenceValue, baseline, spec, sampled);
        if (period != null) {
            return period;
        }

        // 3. 采样 + 低比率 → 不判定
        if (sampled && spec.kind() == MetricKind.RATIO
                && Math.abs(current) < spec.lowRatioFloor()) {
            return new Verdict(VerdictStatus.SKIP_RECORD_ONLY, Double.NaN, "z", Double.NaN,
                    "采样模式下真实值 %.4g%% 低于可判定下限 %.4g%%，只记录不判定"
                            .formatted(current * 100, spec.lowRatioFloor() * 100),
                    cappedConfidence(baseline.confidence(), sampled));
        }

        // 4. 基线可判性
        if (mode == BaselineMode.NONE) {
            return new Verdict(VerdictStatus.OBSERVING, Double.NaN, "z", Double.NaN,
                    "基线积累中，只记录不判定（期间比较结果见上）", baseline.confidence());
        }
        if (mode == BaselineMode.NAIVE) {
            return naive(mode, current, baseline, spec);
        }

        // 5. 动态基线 z
        Verdict z = dynamicZ(current, baseline, spec, sampled);
        if (z != null) {
            return z;
        }

        // 5. 全部未触发
        double deviation = deviationOf(current, baseline.center());
        return new Verdict(VerdictStatus.PASS, zScoreOf(current, baseline), "z", deviation,
                "未触发（z 阈值 %.2f）".formatted(spec.failZ(sampled)),
                cappedConfidence(baseline.confidence(), sampled));
    }

    /**
     * NAIVE：只跟上一期比。
     *
     * <p>冷启动期的两条路之一（feasibility §2.3：硬约束 + 相对上期大幅变化）。
     * 硬约束已在上一步处理；这里只管"变化超过阈值"。
     *
     * <p>不做 z 判定：1–7 点算出的 σ 不可信。
     */
    private static Verdict naive(BaselineMode mode, double current, Baseline baseline,
                                 DetectionSpec spec) {
        double prev = baseline.center();
        if (!Double.isFinite(prev)) {
            return new Verdict(VerdictStatus.OBSERVING, Double.NaN, "ratio", Double.NaN,
                    "基线不足，且没有上一期值可比", baseline.confidence());
        }
        // **上一期为 0 时变化率无定义，不判定。**
        //
        // 实测踩到：某表 11-26 断数（0 行）正确报了 FAIL，但 11-27 又是
        // 0 行时，相对上一期的 0 算出「+0.0%，未超过阈值」→ 判 OBSERVING。
        // 于是**连续断数的第二天就静默了**，而它比第一天更严重。
        //
        // 根因是 deviationOf 对 center == 0 返回 0（除零保护）。那个保护
        // 本身是对的——除以 0 得不出有意义的比率——但把"无定义"当成
        // "没有变化"是错的。
        //
        // 不在这里判 FAIL 是刻意的：判定层不该猜业务语义。空值数这类指标
        // "上期 0、当期 0"是**完全正常的**，一律报异常会天天误报。
        // 连续断数这类硬性约束该由 fixedLower（"分区至少 1 行"）去抓——
        // 它是业务断言，且排在动态判定之前（见类注释的判定顺序）。
        if (prev == 0.0) {
            return new Verdict(VerdictStatus.OBSERVING, Double.NaN, "ratio", Double.NaN,
                    "上一期值为 0，变化率无定义，不判定。"
                            + "若这类指标不该为 0，请配固定下限（如行数至少 1）",
                    baseline.confidence());
        }
        double change = deviationOf(current, prev);
        // 用 ratio 而非 z：冷启动期给一个"变化了多少"比给一个 z 更能被业务方理解
        double magnitude = Math.abs(change);
        boolean directionOk = spec.direction().caresAbout(current - prev);

        if (directionOk && magnitude >= spec.naiveChangeThreshold()) {
            return new Verdict(VerdictStatus.FAIL, change, "ratio", change,
                    "相对上一期变化 %+.1f%%，超过冷启动阈值 %.0f%%"
                            .formatted(change * 100, spec.naiveChangeThreshold() * 100),
                    baseline.confidence());
        }
        return new Verdict(VerdictStatus.OBSERVING, change, "ratio", change,
                "基线不足（冷启动期），变化 %+.1f%% 未超过阈值 %.0f%%"
                        .formatted(change * 100, spec.naiveChangeThreshold() * 100),
                baseline.confidence());
    }

    /**
     * 固定阈值：**业务硬约束，不看动态基线**。
     *
     * <p>典型场景是「空值率必须为 0」「行数不得为 0」——
     * 这类约束在业务上是绝对的，而动态基线会说"平时也这样，很正常"。
     *
     * <p>上下限都可以单独配；两侧都配时判定顺序：上限优先（"太多了"通常比
     * "太少了"更紧急，例如空值率 vs 行数）。
     *
     * @return 触发的判定；未配阈值或未触发时 {@code null}
     */
    private static Verdict fixedThreshold(double current, Baseline baseline,
                                          DetectionSpec spec, boolean sampled) {
        Double upper = spec.fixedUpper();
        Double lower = spec.fixedLower();
        if (upper == null && lower == null) {
            return null;
        }
        double deviation = deviationOf(current, baseline.center());
        Confidence confidence = cappedConfidence(baseline.confidence(), sampled);

        // **上限用 `>=` 而不是 `>`。**
        //
        // 阈值本身是"允许的最大值"，等于它就已经到边界了。实测踩到：
        // 延迟上限配 2 天（172800 秒），而断数两天时算出的延迟**恰好**
        // 172800——用 `>` 会漏掉这个最关键的值，症状是"配了上限但不生效"。
        //
        // 行数下限仍用 `<`：它的语义是"至少 1 行"，而 1 行本身是合法的。
        // 两侧不对称是刻意的，不是笔误。
        if (upper != null && current >= upper) {
            return new Verdict(VerdictStatus.FAIL, Double.NaN, "z", deviation,
                    "硬约束：当前值 %.6g 达到或超过上限 %.6g".formatted(current, upper),
                    confidence);
        }
        if (lower != null && current < lower) {
            return new Verdict(VerdictStatus.FAIL, Double.NaN, "z", deviation,
                    "硬约束：当前值 %.6g 低于下限 %.6g".formatted(current, lower),
                    confidence);
        }
        return null;
    }

    /**
     * 环比 / 同比判定。
     *
     * <p>与 z 判定**并存**：它们回答不同的问题——
     * z 是"相对平时的波动"，期间比较是"相对上一期/上周"。
     * 强趋势序列上 z 会常年报警（每天都在涨），而期间比较会；
     * 周内节奏强的序列上期间比较会误报（周一本来就多），而 z 分桶后会正常。
     *
     * @param reference 参照期的值
     * @return 判定；未配置比较方式、没有参照数据、或未超阈值时 {@code null}
     */
    private static Verdict periodCompare(double current, Double reference, Baseline baseline,
                                         DetectionSpec spec, boolean sampled) {
        if (spec.periodCompare() == null) {
            return null;
        }
        if (reference == null || !Double.isFinite(reference)) {
            // 没有参照期的数据：**不判定**而不是判 PASS。
            // 判 PASS 会让"参照期数据缺失"看起来像"比较过了没问题"
            return null;
        }
        double change = com.liusongboyy.guarddata.engine.compare.PeriodCompare
                .relativeChange(current, reference);
        if (Double.isNaN(change)) {
            // 参照值为 0：变化率无定义。同样不判定
            return null;
        }
        // 方向约束：只关心下跌时，上涨不触发
        if (!spec.direction().caresAbout(current - reference)) {
            return null;
        }
        if (Math.abs(change) < spec.periodChangeThreshold()) {
            return null;
        }

        String label = spec.periodCompare() == com.liusongboyy.guarddata.engine.compare
                .PeriodCompare.MOM ? "环比" : "同比";
        double thresholdPct = spec.periodChangeThreshold() * 100;
        Confidence confidence = cappedConfidence(baseline.confidence(), sampled);

        // 超过阈值的一半以上算 FAIL，介于阈值与一半之间算 WARN。
        // 这样"刚刚超过阈值"不会立刻变成红色告警
        boolean severe = Math.abs(change) >= spec.periodChangeThreshold() * 1.5;
        return new Verdict(
                severe ? VerdictStatus.FAIL : VerdictStatus.WARN,
                change, "ratio", change,
                "%s %+.1f%%（阈值 %.0f%%，参照值 %.6g）"
                        .formatted(label, change * 100, thresholdPct, reference),
                confidence);
    }

    /**
     * 动态基线 z。
     *
     * @return 判定；未触发时 {@code null}
     */
    private static Verdict dynamicZ(double current, Baseline baseline, DetectionSpec spec,
                                    boolean sampled) {
        double center = baseline.center();
        double sigma = baseline.sigma();
        if (!Double.isFinite(center) || !Double.isFinite(sigma) || sigma <= 0) {
            // 基线本身不可用（不该发生：MAD 模式保证 sigma > 0）。
            // 报 OBSERVING 而不是 PASS——"算不出来"不能显示成"正常"
            return new Verdict(VerdictStatus.OBSERVING, Double.NaN, "z", Double.NaN,
                    "基线不可用（σ=%.4g），只记录不判定".formatted(sigma),
                    baseline.confidence());
        }

        double delta = current - center;
        double deviation = deviationOf(current, center);
        double z = Math.abs(delta) / sigma;
        Confidence confidence = cappedConfidence(baseline.confidence(), sampled);

        // 单侧方向：反向偏离不算异常
        if (!spec.direction().caresAbout(delta)) {
            return null;
        }

        // 采样模式下计数类还要求绝对偏离 > 5%（§5.3）：
        // z 会因容差放宽而迟钝，偏离是第二道。
        //
        // **这道闸门必须同时挡 FAIL 和 WARN**，不能只挡 FAIL——
        // 只挡 FAIL 时，采样下 4.5% 的偏离仍会产生 WARN，
        // 于是"4.5% 在采样噪声范围内"这个判断没有生效，
        // 用户照样被采样噪声淹进日报（然后静音）。
        if (sampled && spec.kind() == MetricKind.COUNT
                && Math.abs(deviation) <= spec.sampledMinDeviation()) {
            return null;
        }

        double failZ = spec.failZ(sampled);
        double warnZ = spec.warnZ(sampled);

        if (z >= failZ) {
            return new Verdict(VerdictStatus.FAIL, z, "z", deviation,
                    "z=%.2f 超过阈值 %.2f%s".formatted(z, failZ,
                            sampled ? "（采样模式，基线 %s）".formatted(baseline.describe()) : ""),
                    confidence);
        }
        if (z >= warnZ) {
            return new Verdict(VerdictStatus.WARN, z, "z", deviation,
                    "z=%.2f 超过告警阈值 %.2f".formatted(z, warnZ), confidence);
        }
        return null;
    }

    /**
     * 采样模式下置信度封顶 MEDIUM（需求 §5.3）。
     *
     * <p>不封顶的后果是采样基线也给 HIGH，于是告警走实时推送，
     * 而用户的信任被采样误差消耗掉。
     */
    private static Confidence cappedConfidence(Confidence base, boolean sampled) {
        if (!sampled) {
            return base == null ? Confidence.LOW : base;
        }
        return (base == null ? Confidence.LOW : base).min(Confidence.MEDIUM);
    }

    /**
     * z 分数。σ 不可用时返回 NaN。
     *
     * <p>中心值为 0 时 z 仍然有意义（|x|/σ），所以这里不因 center==0 就返回 NaN。
     */
    private static double zScoreOf(double current, Baseline baseline) {
        double sigma = baseline.sigma();
        if (!Double.isFinite(sigma) || sigma <= 0 || !Double.isFinite(baseline.center())) {
            return Double.NaN;
        }
        return Math.abs(current - baseline.center()) / sigma;
    }

    /**
     * 带符号的相对偏离：{@code (current - center) / center}。
     *
     * <p>中心值为 0 时相对偏离无定义，返回 0——
     * 这时 z 才是主判据（见 {@code 中心为零而当前非零时靠z判}）。
     * 返回 NaN 会让 UI 显示 "NaN%"，而用户会以为是系统坏了。
     */
    static double deviationOf(double current, double center) {
        if (!Double.isFinite(center) || center == 0.0 || !Double.isFinite(current)) {
            return 0.0;
        }
        return (current - center) / Math.abs(center);
    }
}
