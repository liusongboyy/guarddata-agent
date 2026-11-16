package com.liusongboyy.guarddata.engine.detect;

/**
 * 指标的类型。**只影响采样模式的容差放宽**（architecture §5.3）。
 *
 * <table>
 *   <tr><th>类型</th><th>全量 z</th><th>采样 z</th><th>额外要求</th></tr>
 *   <tr><td>COUNT</td><td>3</td><td>4</td><td>偏离 &gt; 5%</td></tr>
 *   <tr><td>RATIO</td><td>3</td><td>4</td><td>真值 &lt; 0.5% 时不判定</td></tr>
 *   <tr><td>AGGREGATE</td><td>3</td><td>3.5</td><td>—</td></tr>
 * </table>
 *
 * <p>聚合对比率对采样更稳：SUM 是线性的，采样误差可以通过比例还原；
 * 而 COUNT(DISTINCT) 的误差是系统性的（样本越少去重数越低）。
 */
public enum MetricKind {
    /** 行数、唯一值数。 */
    COUNT,
    /** 空值率、重复率等比率。 */
    RATIO,
    /** SUM / AVG / MAX / MIN 等聚合。 */
    AGGREGATE
}
