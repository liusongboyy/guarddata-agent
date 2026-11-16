package com.liusongboyy.guarddata.engine.attribution;

import java.util.ArrayList;
import java.util.List;

/**
 * 归因编排：L1 → L2，按预算与状态产出结论。**纯函数。**
 *
 * <h2>三层职责分开</h2>
 *
 * <ul>
 *   <li>{@link L1Analyzer}：数据层排查（同行数变了吗、延迟异常吗）</li>
 *   <li>{@link Adtributor}：单维度下钻（EP + surprise）</li>
 *   <li>本类：决定"要不要继续下钻"、"哪几层产出了结论"、"最终状态是什么"</li>
 * </ul>
 *
 * <h2>什么时候不归因</h2>
 *
 * <ul>
 *   <li><strong>无维度可下钻</strong> → {@code NOT_APPLICABLE}（不是 FAILED）。
 *       表行数异常且没有维度候选时，维度归因本来就不适用</li>
 *   <li><strong>L1 已经给出确定结论</strong>（数据没进来）→ 不再下钻。
 *       此时按维度拆会给出误导性结论：各切片占比根本没变，只是整体等比例缩小</li>
 * </ul>
 *
 * <h2>什么时候 PARTIAL</h2>
 *
 * <p>预算耗尽（维度数超过 {@code maxDimensions}）或某个维度算不了
 * （总变化为零、JS 散度无定义）时。**已有的 findings 仍然要返回**——
 * "归因了 2/3 个维度"比"归因失败"有用得多。
 */
public final class AttributionEngine {

    /** 维度基数上限。超过它的维度不自动下钻（issue 04）。 */
    static final long MAX_CARDINALITY = 50;

    /** 解释力阈值（Adtributor 原文 / issue 04）。 */
    static final double THRESHOLD = Adtributor.DEFAULT_THRESHOLD;

    private AttributionEngine() {
    }

    /**
     * 归因。
     *
     * @param plan       输入
     * @param slices     各维度的两期分布（由 service 查好）。可以为空——
     *                   那意味着"没查维度"
     * @return 归因结果
     */
    public static AttributionResult attribute(AttributionPlan plan,
                                              List<AttributionPlan.DimensionSlices> slices) {
        if (plan == null) {
            return AttributionResult.failed("归因输入为空");
        }
        List<Finding> findings = new ArrayList<>();

        // ── L1：数据层排查 ──
        List<Finding> l1 = L1Analyzer.analyze(plan);
        findings.addAll(l1);

        // L1 已给出"数据没进来"的确定结论 → 停止。
        // 此时按维度拆会误导：各切片占比没变，只是整体等比例缩小
        boolean dataMissing = l1.stream()
                .anyMatch(f -> f.statement().contains("数据没有进来"));
        if (dataMissing) {
            return AttributionResult.complete(findings, 0);
        }

        // ── L2：维度下钻 ──
        List<AttributionPlan.DimensionRef> dims = plan.dimensions().stream()
                .filter(d -> d.cardinality() <= MAX_CARDINALITY)
                .toList();

        if (dims.isEmpty()) {
            // 无维度可下钻：这是"不适用"，不是"失败"
            if (findings.isEmpty()) {
                return AttributionResult.notApplicable(
                        "这张表没有配置可下钻的维度，无法定位到具体切片。"
                                + "建议在接入向导里补上区域/渠道等维度");
            }
            // 有 L1 结论但没有维度：仍是 NOT_APPLICABLE（维度归因不适用）
            return new AttributionResult(AttributionStatus.NOT_APPLICABLE, findings,
                    "可下钻的维度为空（或全部超过基数上限 50）", 0);
        }

        int budget = Math.min(plan.maxDimensions(), dims.size());
        int tried = 0;
        boolean partial = false;
        String partialReason = null;

        for (AttributionPlan.DimensionSlices slice : slices == null
                ? List.<AttributionPlan.DimensionSlices>of() : slices) {
            if (tried >= budget) {
                partial = true;
                partialReason = "维度预算已用完（最多 %d 个），其余 %d 个维度未下钻"
                        .formatted(budget, dims.size() - tried);
                break;
            }
            tried++;
            Selection sel = Adtributor.select(slice.base(), slice.current(), THRESHOLD);
            if (sel.skipReason() != null) {
                partial = true;
                if (partialReason == null) {
                    partialReason = "维度「%s」无法下钻：%s"
                            .formatted(slice.dimension(), sel.skipReason());
                }
                continue;
            }
            findings.add(toFinding(slice.dimension(), sel));
        }

        // service 没查某些维度（比如 SQL 超时）也算 partial
        if (slices == null || slices.size() < dims.size()) {
            partial = true;
            if (partialReason == null) {
                partialReason = "只完成了 %d/%d 个维度的下钻"
                        .formatted(slices == null ? 0 : slices.size(), dims.size());
            }
        }

        if (partial) {
            return AttributionResult.partial(findings, partialReason, tried);
        }
        return AttributionResult.complete(findings, tried);
    }

    /**
     * 把一个维度的选择结果转成 finding。
     *
     * <p>证据里带基期/本期/EP——**用户可以拿计算器验一遍**。
     * 这是"归因可信"的唯一实现方式。
     */
    static Finding toFinding(String dimension, Selection sel) {
        if (!sel.explained()) {
            // 验收 A5：明说分散，不编原因
            return Finding.builder(Finding.Layer.L2,
                            "维度「%s」上降幅分散，没有单一切片能解释超过 %.0f%% 的变化"
                                    .formatted(dimension, THRESHOLD * 100))
                    .evidence("该维度总变化", fmt(sel.totalDelta()))
                    .evidence("各取值变化幅度", "接近")
                    .source("GROUP BY " + dimension)
                    .build();
        }
        AttributedValue top = sel.values().get(0);
        StringBuilder who = new StringBuilder();
        for (AttributedValue v : sel.values()) {
            if (who.length() > 0) {
                who.append("、");
            }
            who.append(v.value());
        }
        return Finding.builder(Finding.Layer.L2,
                        "维度「%s」上 %s 合计解释了 %.0f%% 的变化"
                                .formatted(dimension, who, sel.coverage() * 100))
                .evidence("基期", fmt(top.baseValue()))
                .evidence("本期", fmt(top.currentValue()))
                .evidence("变化", fmt(top.delta()))
                .evidence("EP", fmt(top.explanationPower()))
                .evidence("surprise", String.format(java.util.Locale.ROOT, "%.4f",
                        top.surprise()))
                .evidence("涉及取值", who.toString())
                .source("GROUP BY " + dimension + "（基期 vs 本期）")
                .build();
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
