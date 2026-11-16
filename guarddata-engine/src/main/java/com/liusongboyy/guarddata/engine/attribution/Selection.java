package com.liusongboyy.guarddata.engine.attribution;

import java.util.List;

/**
 * 一个维度的归因结论。
 *
 * <h2>{@code explained == false} 也是结论</h2>
 *
 * <p>验收 A5：「降幅分散 → **不编具体原因**」。选不出能解释 67% 的取值时，
 * 正确的输出是"降幅分散在所有维度上，不是某个切片的问题"，
 * 而不是硬挑一个最大的说"可能是华东"。
 *
 * <p>{@code skipReason} 与"没解释到"是两件事：
 * <ul>
 *   <li>{@code skipReason != null} —— 这个维度**算不了**（总变化为零、JS 散度无定义）</li>
 *   <li>{@code skipReason == null && !explained} —— 算得了，但没有取值的贡献够大</li>
 * </ul>
 * 混同会让"维度基数太高没法下钻"与"确实分散"看起来一样。
 *
 * @param values     选中的取值，按 EP 降序；未选时为空
 * @param explained  是否达到解释力阈值
 * @param totalDelta 该维度的总变化量（各取值 delta 之和）
 * @param skipReason 无法计算的原因；能算时为 null
 */
public record Selection(
        List<AttributedValue> values,
        boolean explained,
        double totalDelta,
        String skipReason
) {

    public Selection {
        values = values == null ? List.of() : List.copyOf(values);
    }

    /** 该维度算不了。 */
    public static Selection skipped(String reason) {
        return new Selection(List.of(), false, 0.0, reason);
    }

    /** 相加的解释力。 */
    public double coverage() {
        return values.stream().mapToDouble(AttributedValue::explanationPower).sum();
    }

    /** 人话结论。 */
    public String describe(String dimension) {
        if (skipReason != null) {
            return "维度「%s」无法下钻：%s".formatted(dimension, skipReason);
        }
        if (!explained) {
            return "维度「%s」上降幅分散，没有单一切片能解释超过 %.0f%% 的变化"
                    .formatted(dimension, 67.0);
        }
        String who = String.join("、", values.stream().map(AttributedValue::value).toList());
        return "维度「%s」上 %s 合计解释了 %.0f%% 的变化"
                .formatted(dimension, who, coverage() * 100);
    }
}
