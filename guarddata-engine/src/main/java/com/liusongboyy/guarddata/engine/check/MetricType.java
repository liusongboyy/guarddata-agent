package com.liusongboyy.guarddata.engine.check;

import java.util.Locale;

/**
 * 内置指标类型。对应 {@code gd_check.metric_json.type}。
 *
 * <p>这些是"接入即开始积累、不需要人写规则"的通用指标（feasibility §1.1 的 DO 侧）。
 * 业务指标走 {@code EXPRESSION}（人写 SQL 片段，ADR-0005），不在这里。
 *
 * <p>**刻意不含"空值个数""平均值波动率"这类模板**：DataWorks 有 37 种，
 * 而本项目 MVP 只需要这几个——每多一种就要多一套采集 SQL、多一组测试、
 * 多一处判定语义。第 21 个指标真需要时再加。
 */
public enum MetricType {

    /** 表行数。完整性。方向只关心下跌。 */
    ROW_COUNT,
    /** 列空值率。完整性。方向只关心上涨。 */
    NULL_RATE,
    /** 列唯一值数。基数漂移。方向双侧（涨跌都可能有问题）。 */
    DISTINCT_COUNT,
    /** 数据延迟（秒）。及时性。方向只关心上涨。 */
    FRESHNESS,
    /** 结构变更。只看"有没有变化"，没有数值基线。 */
    SCHEMA_CHANGE,
    /** 枚举值集合。新出现的取值往往就是问题。 */
    ENUM_SET,
    /** 人写的 SQL 表达式（ADR-0005）。 */
    EXPRESSION;

    /** 这个指标是不是比率类。决定采样容差与低比率可判定下限。 */
    public boolean isRatio() {
        return this == NULL_RATE;
    }

    /** 这个指标有没有"数值基线"可算。结构变更与枚举集没有。 */
    public boolean hasNumericBaseline() {
        return this != SCHEMA_CHANGE && this != ENUM_SET;
    }

    public static MetricType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("指标类型不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知指标类型：" + raw);
        }
    }
}
