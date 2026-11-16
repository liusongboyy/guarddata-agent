package com.liusongboyy.guarddata.engine.attribution;

import java.util.List;

/**
 * 一次归因的完整结果。
 *
 * @param status    四状态（见 {@link AttributionStatus}）
 * @param findings  确定性事实，按阶梯顺序（L1 → L2 → L3 → L4）
 * @param stopReason 未走完时的原因码；{@code COMPLETE} 时为 null
 * @param dimensionsTried 尝试下钻的维度数（预算控制用）
 */
public record AttributionResult(
        AttributionStatus status,
        List<Finding> findings,
        String stopReason,
        int dimensionsTried
) {

    public AttributionResult {
        if (status == null) {
            throw new IllegalArgumentException("归因结果必须带状态");
        }
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    /** 这类异常不该归因。**不是失败**。 */
    public static AttributionResult notApplicable(String reason) {
        return new AttributionResult(AttributionStatus.NOT_APPLICABLE, List.of(), reason, 0);
    }

    /** 归因坏了。**不展示任何推测**。 */
    public static AttributionResult failed(String reason) {
        return new AttributionResult(AttributionStatus.FAILED, List.of(), reason, 0);
    }

    /** 走完了。 */
    public static AttributionResult complete(List<Finding> findings, int dims) {
        return new AttributionResult(AttributionStatus.COMPLETE, findings, null, dims);
    }

    /** 部分完成：有 findings 但没走完。 */
    public static AttributionResult partial(List<Finding> findings, String reason, int dims) {
        return new AttributionResult(AttributionStatus.PARTIAL, findings, reason, dims);
    }

    public boolean hasFindings() {
        return status.hasFindings() && !findings.isEmpty();
    }

    /** 供卡片：只取 L1 与最有价值的一条 L2。 */
    public List<Finding> topFindings(int limit) {
        if (findings.isEmpty()) {
            return List.of();
        }
        // L1 的结论优先：它回答"是不是数据本身没进来"，那是最该先排除的
        List<Finding> sorted = findings.stream()
                .sorted(java.util.Comparator.comparingInt(
                        f -> f.layer() == Finding.Layer.L1 ? 0 : 1))
                .toList();
        return sorted.subList(0, Math.min(limit, sorted.size()));
    }
}
