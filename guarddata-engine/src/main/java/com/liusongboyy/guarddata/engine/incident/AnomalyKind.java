package com.liusongboyy.guarddata.engine.incident;

/**
 * 异常的"类"。冷却期的隔离维度（需求 F4.4：「同一检查**同类**异常」）。
 *
 * <h2>为什么需要它，而不是只用检查 id</h2>
 *
 * <p>一条检查可能报两种性质完全不同的异常：行数"掉了一半"与行数"涨了十倍"。
 * 前者是数据没进来、后者可能是重复加载——它们不是同一件事，
 * 压住后者不该因为前者刚推过 2 小时。
 *
 * <p>但也不能按"每次的具体值"分——那样每期都是新类型，冷却永远不生效。
 */
public enum AnomalyKind {

    /** 行数下跌。最常见的"数据没进来"。 */
    ROW_COUNT_DROP,
    /** 行数上涨。重复加载、口径变化、上游补数。 */
    ROW_COUNT_SPIKE,
    /** 空值率上涨。 */
    NULL_RATE_SPIKE,
    /** 唯一值数下跌。基数塌缩，可能是取值被统一了。 */
    DISTINCT_COUNT_DROP,
    /** 唯一值数上涨。基数膨胀，可能是新数据源接入。 */
    DISTINCT_COUNT_SPIKE,
    /** 数据延迟。分区产出变慢。 */
    FRESHNESS_DELAY,
    /** 结构变更。 */
    SCHEMA_CHANGE,
    /** 枚举值集合出现新取值。 */
    ENUM_SET_CHANGED,
    /** 业务指标（EXPRESSION）的异常。涨跌都归这一类。 */
    METRIC_DEVIATION;

    /**
     * 由指标类型与偏离方向推出。
     *
     * @param metricType 指标类型名（engine 的 {@code MetricType} 的 name）
     * @param deviation  带符号的偏离；正数表示变大
     */
    public static AnomalyKind of(String metricType, double deviation) {
        boolean up = deviation > 0;
        return switch (metricType == null ? "" : metricType.toUpperCase(java.util.Locale.ROOT)) {
            case "ROW_COUNT" -> up ? ROW_COUNT_SPIKE : ROW_COUNT_DROP;
            case "NULL_RATE" -> NULL_RATE_SPIKE;
            case "DISTINCT_COUNT" -> up ? DISTINCT_COUNT_SPIKE : DISTINCT_COUNT_DROP;
            case "FRESHNESS" -> FRESHNESS_DELAY;
            case "SCHEMA_CHANGE" -> SCHEMA_CHANGE;
            case "ENUM_SET" -> ENUM_SET_CHANGED;
            // EXPRESSION 以及任何未来新增的类型：归到业务指标偏离。
            // 关键是**不要抛异常**——一条未识别的类型不该让整个事件合并失败
            default -> METRIC_DEVIATION;
        };
    }
}
