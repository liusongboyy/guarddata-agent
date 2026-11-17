package com.liusongboyy.guarddata.engine.datasource.dialect;

/**
 * Elasticsearch（通过 x-pack SQL 插件）。
 *
 * <h2>它不是"另一种 MySQL"</h2>
 *
 * <p>ES 的 SQL 是一个**翻译层**：把 SQL 翻成 ES 的 query DSL 与聚合。
 * 所以它的能力边界不是"哪种 SQL 语法支持"，而是"能不能翻成 ES 做得好的事"。
 * 具体地：
 *
 * <ul>
 *   <li><b>单表聚合</b> ✅ —— {@code COUNT(*)}, {@code COUNT(DISTINCT x)},
 *       {@code AVG}, {@code SUM}, {@code GROUP BY}</li>
 *   <li><b>JOIN</b> ❌ —— 不支持（本项目也不用）</li>
 *   <li><b>带聚合的子查询</b> ❌ —— 不支持（本项目也不用）</li>
 *   <li><b>聚合结果按指标排序</b> ⚠️ —— 只能在分组键上排，
 *       按指标排要客户端排序且上限 65535 行</li>
 * </ul>
 *
 * <h2>标识符用双引号</h2>
 *
 * <p>ES 的 SQL 语法接受反引号（MySQL 风格）与双引号（ANSI 风格），
 * 而双引号更接近它文档里的写法。这里用双引号。
 *
 * <h2>时间列的类型差异</h2>
 *
 * <p>ES 里的时间字段在映射上是 {@code date}，SQL 层看到的是 {@code TIMESTAMP}。
 * 与关系库的 {@code DATE} 相比，比较时不需要额外转换——
 * ES 会自动解析 ISO 字符串。所以时间条件仍然是
 * {@code "dt" >= '2026-11-15'} 这种形态。
 */
public class ElasticsearchDialect implements SqlDialect {

    @Override
    public String id() {
        return "ELASTICSEARCH";
    }

    @Override
    public String displayName() {
        return "Elasticsearch（x-pack SQL）";
    }

    @Override
    public String quoteIdentifier(String raw) {
        // 双引号，与 ES SQL 文档的写法一致
        return SqlDialect.quoteWith('"', raw);
    }

    @Override
    public String monthBucket(String columnExpression) {
        // ES 的 DATE_FORMAT 与 MySQL 同一个模式语言（%Y-%m）
        return "DATE_FORMAT(" + columnExpression + ", '%Y-%m')";
    }

    @Override
    public String yearBucket(String columnExpression) {
        // YEAR() 是标量函数，ES 支持
        return "YEAR(" + columnExpression + ")";
    }

    @Override
    public String addInterval(String unit, String expression, int amount) {
        if (!"YEAR".equals(unit) && !"MONTH".equals(unit) && !"DAY".equals(unit)) {
            throw new IllegalArgumentException("时间平移只支持 YEAR / MONTH / DAY，实际：" + unit);
        }
        // ES 的写法：DATE_ADD(expr, INTERVAL n UNIT)
        // 与 MySQL 同形，但 INTERVAL 的单位后面不带引号
        return "DATE_ADD(" + expression + ", INTERVAL " + amount + " " + unit + ")";
    }

    @Override
    public String timeDiffToNumber(String unit, String startExpr, String endExpr) {
        // TIMESTAMPDIFF 是 ES 支持的标量函数
        return "TIMESTAMPDIFF(" + unit + ", " + startExpr + ", " + endExpr + ")";
    }

    /**
     * ES 不支持 {@code LIMIT} 的前缀形式。
     *
     * <p>它支持的是 SQL 标准的 {@code LIMIT n}（后缀），所以这里沿用默认实现。
     * 但要注意：**ES 的默认返回行数是 1000**，而 {@code LIMIT} 超过 10000
     * 会被 ES 拒绝（与 {@code max_result_window} 相关）。
     * 数据质量的查询都是单值聚合，不会碰到这个限制。
     */
    @Override
    public String limitSuffix(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("行数限制必须为正数，实际 " + limit);
        }
        return "LIMIT " + limit;
    }
}
