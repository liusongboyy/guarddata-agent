package com.liusongboyy.guarddata.engine.attribution;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L3 交叉下钻：在最优切片的**内部**再按第二个维度拆一次。**纯函数。**
 *
 * <h2>为什么单维度不够</h2>
 *
 * <p>L2 说「华东 解释了 82%」。而处置的人下一步一定问：
 * 「华东的什么？」——渠道？品类？门店？
 *
 * <p>不回答这个问题，归因就停在了一个**人还要再查一步**的位置。
 * 而这一步是完全可以自动做的：把 L2 选出的切片当作过滤条件，
 * 在它内部按另一个维度再跑一次分布。
 *
 * <h2>三个必须处理的边界</h2>
 *
 * <ol>
 *   <li><b>切片内样本太少</b>：华东只占 300 行时，再拆成 4 个渠道
 *       每格几十行，JS 散度会被噪声主导。看的是**绝对行数下限**，
 *       不是比例——比例高但基数小同样不可靠</li>
 *   <li><b>拆出来的切片与父切片没有区别</b>：华东 82% 的变化集中在
 *       「华东 × 直营」70%，而直营本来就占华东的 85%——那是"华东的构成
 *       没变"，不是"直营有问题"。判据是**切片内的占比有没有显著变化**</li>
 *   <li><b>两个维度强相关</b>：区域与门店往往一一对应，交叉拆出来的
 *       "华东 × 上海门店"只是把同一件事换个说法</li>
 * </ol>
 *
 * <h2>为什么不对第一个维度再拆一次</h2>
 *
 * <p>L2 已经报过它了。同一个维度内再按自己拆没有意义。
 */
public final class CrossDrill {

    /** 切片内绝对行数下限。低于它就不拆——样本太少，拆出来的结论不可信。 */
    public static final double MIN_SLICE_ROWS = 1000;

    /** 交叉切片的解释力阈值。比 L2 高：越往下钻，越容易找到"能解释 67%"的巧合。 */
    public static final double THRESHOLD = 0.5;

    private CrossDrill() {
    }

    /**
     * 一次交叉下钻的输入。
     *
     * @param parentDimension L2 选出的维度（如 {@code region_code}）
     * @param parentValues    L2 选出的取值（如 {@code ["华东"]}）
     * @param childDimension  要在内部再拆的维度（如 {@code channel_code}）
     * @param base           父切片**内部**的基期分布（按 childDimension）
     * @param current        父切片**内部**的本期分布
     * @param parentBaseRows 父切片基期的绝对行数，用于样本量检查
     */
    public record Input(
            String parentDimension,
            List<String> parentValues,
            String childDimension,
            Map<String, Double> base,
            Map<String, Double> current,
            double parentBaseRows
    ) {
        public Input {
            parentValues = parentValues == null ? List.of() : List.copyOf(parentValues);
            base = base == null ? Map.of() : Map.copyOf(base);
            current = current == null ? Map.of() : Map.copyOf(current);
        }
    }

    /**
     * 交叉下钻。
     *
     * @return 拆不下去时返回带 {@code skipReason} 的结果，而不是 null——
     *         调用方要能在界面上说清"为什么没有更深一层"
     */
    public static Result drill(Input in) {
        if (in == null) {
            return Result.skip("交叉下钻输入为空");
        }
        if (in.parentValues().isEmpty()) {
            return Result.skip("上游没有选出具体切片，无从交叉");
        }
        if (in.childDimension() == null || in.childDimension().isBlank()
                || in.childDimension().equals(in.parentDimension())) {
            return Result.skip("没有第二个可用维度（或它与父维度相同）");
        }
        if (in.parentBaseRows() < MIN_SLICE_ROWS) {
            return Result.skip("切片「%s=%s」基期只有 %s 行，样本太少，交叉拆出来的结论不可信"
                    .formatted(in.parentDimension(), String.join("/", in.parentValues()),
                            fmt(in.parentBaseRows())));
        }

        // 复用 L2 的 Adtributor：交叉下钻本质上是"在子集上做同一个计算"
        Selection sel = Adtributor.select(in.base(), in.current(), THRESHOLD);
        if (sel.skipReason() != null) {
            return Result.skip("切片内按「%s」拆分无法下钻：%s"
                    .formatted(in.childDimension(), sel.skipReason()));
        }
        if (!sel.explained()) {
            // 分散是**有效结论**，不是跳过：说明问题不在这个维度上
            return Result.dispersed(sel,
                    "切片「%s」内部按「%s」拆分，降幅分散，没有单一切片占主导"
                            .formatted(String.join("/", in.parentValues()), in.childDimension()));
        }

        return Result.explained(sel, in);
    }

    /**
     * 交叉下钻的结果。
     *
     * @param slice   选出的子切片（如 {@code 直营}）；分散或跳过时为 null
     * @param skipReason 拆不下去的原因；成功时为 null
     * @param dispersed 是否"拆了但分散"——这是结论，不是失败
     */
    public record Result(
            String parentDimension,
            List<String> parentValues,
            String childDimension,
            String slice,
            double coverage,
            double shareInsideParent,
            String skipReason,
            boolean dispersed,
            List<Finding> findings
    ) {
        public boolean hasFinding() {
            return !findings.isEmpty();
        }

        static Result skip(String reason) {
            return new Result(null, List.of(), null, null, 0, 0, reason, false, List.of());
        }

        static Result dispersed(Selection sel, String statement) {
            Finding f = Finding.builder(Finding.Layer.L3, statement)
                    .evidence("该维度总变化", fmt(sel.totalDelta()))
                    .source("交叉 GROUP BY（切片内）")
                    .build();
            return new Result(null, List.of(), null, null, 0, 0, null, true, List.of(f));
        }

        static Result explained(Selection sel, Input in) {
            AttributedValue top = sel.values().get(0);

            // 子切片在父切片**内部**的占比：判断"这个子切片是不是本来就占大头"
            double baseTotal = sum(in.base());
            double shareBase = baseTotal == 0 ? 0 : top.baseValue() / baseTotal;
            double shareCurrent = top.currentValue() / Math.max(1e-9, sum(in.current()));

            List<Finding> out = new ArrayList<>();
            Finding.Builder b = Finding.builder(Finding.Layer.L3,
                            "%s 内部，%s 占子切片变化的 %.0f%%（基期占本切片 %.0f%% → 本期 %.0f%%）"
                                    .formatted(String.join("/", in.parentValues()),
                                            top.value(), sel.coverage() * 100,
                                            shareBase * 100, shareCurrent * 100))
                    .evidence("父切片", String.join("/", in.parentValues()))
                    .evidence("交叉维度", in.childDimension())
                    .evidence("子切片", top.value())
                    .evidence("基期", fmt(top.baseValue()))
                    .evidence("本期", fmt(top.currentValue()))
                    .evidence("变化", fmt(top.delta()))
                    .evidence("解释力", String.format(java.util.Locale.ROOT, "%.0f%%",
                            sel.coverage() * 100))
                    .evidence("子切片占父切片（基期）", String.format(java.util.Locale.ROOT,
                            "%.0f%%", shareBase * 100))
                    .evidence("子切片占父切片（本期）", String.format(java.util.Locale.ROOT,
                            "%.0f%%", shareCurrent * 100))
                    .source("交叉 GROUP BY " + in.childDimension()
                            + "（切片 " + in.parentDimension() + "="
                            + String.join("/", in.parentValues()) + " 内）");

            // **占比基本没变时要明说**：那不是"这个子切片有问题"，
            // 而是"整个父切片等比例缩小了"。两者下一步动作完全不同
            if (Math.abs(shareCurrent - shareBase) < 0.05) {
                b.evidence("注意", "子切片在父切片内的占比几乎没变，"
                        + "更可能是整个切片等比例缩小");
            }
            out.add(b.build());
            return new Result(in.parentDimension(), in.parentValues(), in.childDimension(),
                    top.value(), sel.coverage(), shareBase, null, false, out);
        }
    }

    private static double sum(Map<String, Double> m) {
        return m.values().stream().filter(v -> v != null && Double.isFinite(v))
                .mapToDouble(Double::doubleValue).sum();
    }

    private static String fmt(double v) {
        if (!Double.isFinite(v)) {
            return "-";
        }
        return Math.abs(v - Math.rint(v)) < 1e-9
                ? String.format(java.util.Locale.ROOT, "%.0f", v)
                : String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    /**
     * 从候选维度里挑"最值得再拆"的一个。
     *
     * <p>判据：**与父维度不同**，且基数在合理范围内。优先选基数小的——
     * 基数 20 的维度拆出来，每个子切片还能有足够样本；基数 50 的拆完
     * 大概率触发样本量下限。
     */
    public static java.util.Optional<AttributionPlan.DimensionRef> pickChild(
            String parentDimension, List<AttributionPlan.DimensionRef> dimensions) {
        return dimensions.stream()
                .filter(d -> !d.column().equals(parentDimension))
                .filter(d -> d.cardinality() >= 2 && d.cardinality() <= AttributionEngine.MAX_CARDINALITY)
                .min(Comparator.comparingLong(AttributionPlan.DimensionRef::cardinality));
    }
}
