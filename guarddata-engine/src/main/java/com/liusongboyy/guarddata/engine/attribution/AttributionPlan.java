package com.liusongboyy.guarddata.engine.attribution;

import java.util.List;
import java.util.Map;

/**
 * 归因要用的输入：当前异常 + 可下钻的维度 + L1 的对照数据。
 *
 * <p>**这是纯数据，不含 SQL 也不含连接。** 取数由 service 层做，
 * 算结论由 engine 做。这样归因逻辑能被单测覆盖，也能被 M5 的历史回放复用。
 *
 * @param anomaly       当前异常
 * @param dimensions    可下钻的维度候选（ADR-0005 的 rank ≤ 50）
 * @param l1Signals     L1 数据层排查的信号：同类指标是否也异常
 * @param maxDimensions 最多下钻几个维度（预算）
 * @param maxSqlPerDimension 每个维度最多几条 SQL
 */
public record AttributionPlan(
        AnomalyRef anomaly,
        List<DimensionRef> dimensions,
        List<L1Signal> l1Signals,
        int maxDimensions,
        int maxSqlPerDimension
) {

    public AttributionPlan {
        dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
        l1Signals = l1Signals == null ? List.of() : List.copyOf(l1Signals);
    }

    /**
     * 异常的最小描述。engine 不依赖 service 的实体。
     *
     * @param kind       异常类别（ROW_COUNT_DROP 等）
     * @param metricType 指标类型（ROW_COUNT / NULL_RATE / EXPRESSION ...）
     * @param columnName 列级检查的列名；表级为 null
     * @param deviation  带符号偏离
     */
    public record AnomalyRef(
            String kind,
            String metricType,
            String columnName,
            double deviation
    ) {
    }

    /**
     * 一个可下钻的维度。
     *
     * @param column      列名
     * @param cardinality 基数（画像时算出的）
     */
    public record DimensionRef(String column, long cardinality) {
    }

    /**
     * L1 的一个信号：同一张表的其它指标在同期是否也异常。
     *
     * <p>它回答的是"数据没进来"这个最常见的根因：
     * 如果行数也掉了 38%（和金额一样的幅度），那问题不在金额的口径，
     * 而在上游根本没送数据。
     *
     * @param metricType  指标类型
     * @param columnName  列名（表级为 null）
     * @param deviation   偏离
     * @param alsoFailed  是否也判定了 FAIL/WARN
     */
    public record L1Signal(
            String metricType,
            String columnName,
            double deviation,
            boolean alsoFailed
    ) {
        /** 有没有列名。 */
        public boolean isColumnLevel() {
            return columnName != null && !columnName.isBlank();
        }
    }

    /**
     * 各维度两期的分布。由 service 层查出来，engine 只算。
     *
     * @param dimension 维度列名
     * @param base      基期分布
     * @param current   本期分布
     */
    public record DimensionSlices(
            String dimension,
            Map<String, Double> base,
            Map<String, Double> current
    ) {
    }
}
