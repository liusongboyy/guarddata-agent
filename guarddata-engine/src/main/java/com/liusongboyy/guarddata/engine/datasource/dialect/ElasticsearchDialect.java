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
     * text 字段必须用它的 {@code .keyword} 兄弟。
     *
     * <h2>这是本方言最容易出错的一处</h2>
     *
     * <p>ES 的 {@code text} 字段在索引时被分词，于是范围比较与 GROUP BY
     * 都会**静默给出错的结果**：{@code WHERE "time" >= '2026-09-01'}
     * 返回 0 行（不是报错），{@code GROUP BY "alias"} 按词分组。
     *
     * <p>实测（ES 6.8.6）：同一个时间条件，text 返回 0、{@code .keyword} 返回 1。
     * "返回 0 行"在数据质量产品里是最危险的失败形态——
     * 它看起来像"数据没了"，而真实原因是查询写错了。
     *
     * <p>所以：mapping 是 {@code text} 时改用 {@code <列名>.keyword}，
     * 其余情况（keyword / 数值 / date）原样引用。
     */
    @Override
    public String filterableColumn(String column, String mapping) {
        if (column == null || column.isBlank()) {
            throw new IllegalArgumentException("列名不能为空");
        }
        // 已经是 .keyword 子字段，或者 mapping 说明它本身就可聚合
        if (column.endsWith(".keyword") || !isTextField(mapping)) {
            return quoteIdentifier(column);
        }
        return quoteIdentifier(column + ".keyword");
    }

    /** 这个 mapping 是不是会被分词的 text。 */
    static boolean isTextField(String mapping) {
        return mapping != null && "text".equalsIgnoreCase(mapping.trim());
    }

    /**
     * 空值数：{@code COUNT(*) - COUNT(col)}。
     *
     * <h2>为什么不用 CASE WHEN</h2>
     *
     * <p>ES 6.8 的 SQL 解析器**完全不支持 {@code CASE WHEN}**，实测三种写法都报
     * {@code mismatched input 'WHEN' expecting ...}：
     * {@code SUM(CASE WHEN ... END)}、{@code SUM((CASE ...))}、
     * {@code COUNT(CASE WHEN ...)}。
     *
     * <p>而 {@code COUNT(col)} 不计 NULL，所以"行数减非空数"就是空值数。
     * 这个写法反而是 SQL 里的经典取法，只是对 {@code TEXT} 类型在部分库上
     * 行为依赖版本——而在 ES 上没有这个问题（它按 keyword 精确计数）。
     */
    @Override
    public String nullCountExpression(String colExpression) {
        // **必须包 COALESCE。**
        //
        // 空表上 COUNT(col) 返回 0、COUNT(*) 返回 0，但若这一列在 ES 里
        // 全是 null，COUNT(col) 仍是 0 —— 而某些聚合组合下会是 NULL，
        // 于是 0 - NULL = NULL。画像会把 NULL 当成"取不到值"而抛异常
        // （实测：空表画像报"n0 是 NULL"）。
        return "COALESCE(COUNT(*) - COUNT(" + colExpression + "), 0)";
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
