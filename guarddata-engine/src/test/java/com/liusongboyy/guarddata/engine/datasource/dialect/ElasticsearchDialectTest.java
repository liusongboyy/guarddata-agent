package com.liusongboyy.guarddata.engine.datasource.dialect;

import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
import com.liusongboyy.guarddata.engine.check.ColumnRef;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ES 方言：渲染出的 SQL 必须是 ES 6.8 的 SQL 插件能接受的形态。
 *
 * <p>这是"能不能支持 ES"的**唯一实质检验**——方言类写得再漂亮，
 * 渲染出的 SQL 语法不对就是不能用。而 ES 的 SQL 是翻译层，
 * 语法错的表现往往是"字段不存在"而不是"语法错误"，更容易误诊。
 */
@DisplayName("ES 方言")
class ElasticsearchDialectTest {

    private final ElasticsearchDialect es = new ElasticsearchDialect();
    private final LocalDate DAY = LocalDate.of(2026, 11, 15);

    private MetricSqlRenderer renderer() {
        return new MetricSqlRenderer(es);
    }

    @Test
    void 标识符用双引号() {
        assertEquals("\"orders\"", es.quoteIdentifier("orders"));
        // 引号内的引号要转义，否则从一个名字变成两个 token
        assertEquals("\"a\"\"b\"", es.quoteIdentifier("a\"b"));
    }

    @Test
    void 行数检查渲染成单表聚合() {
        // ES 6.8 支持 COUNT(*)、WHERE 范围、单表 —— 这条落在能力内
        RenderedSql sql = renderer().rowCount("orders", "dt", DAY, null);

        assertEquals("SELECT COUNT(*) AS v FROM \"orders\" "
                + "WHERE \"dt\" >= ? AND \"dt\" < ?", sql.sql());
        assertEquals(2, sql.params().size());
        assertEquals("2026-11-15", sql.params().get(0));
        assertEquals("2026-11-16", sql.params().get(1));
    }

    @Test
    void 唯一值数用COUNT_DISTINCT() {
        // ES 的 COUNT(DISTINCT) 是支持的（走 cardinality 聚合）
        RenderedSql sql = renderer().distinctCount("orders", "dt", ColumnRef.of("user_id"), DAY, null);
        assertTrue(sql.sql().contains("COUNT(DISTINCT \"user_id\")"), sql.sql());
    }

    @Test
    void 空值率不用CASE_WHEN而是COUNT相减() {
        // **ES 6.8 完全不支持 CASE WHEN**（实测三种写法都报 mismatched input 'WHEN'）。
        // 关系库的 SUM(CASE WHEN col IS NULL THEN 1 ELSE 0 END) 在这里不能用。
        // 等价写法：COUNT(*) - COUNT(col) —— COUNT(col) 不计 NULL。
        RenderedSql sql = renderer().nullRate("orders", "dt", ColumnRef.of("region"), DAY, null);

        assertFalse(sql.sql().contains("CASE"), "ES 不支持 CASE WHEN：" + sql.sql());
        assertTrue(sql.sql().contains("COUNT(*) - COUNT(\"region\")"), sql.sql());
        // 分母是总行数
        assertTrue(sql.sql().contains("/ COUNT(*)"), sql.sql());
    }

    @Test
    void text字段自动换成keyword() {
        // ES 的 text 字段被分词：对 text 做范围比较会**静默返回 0 行**。
        // 实测：同一个时间条件，text 返回 0、.keyword 返回 1。
        // 这种"返回 0 行"是最危险的失败形态——看起来像"数据没了"
        assertEquals("\"time.keyword\"", es.filterableColumn("time", "text"));
        // 已经是 .keyword 的不重复加
        assertEquals("\"time.keyword\"", es.filterableColumn("time.keyword", "keyword"));
        // 非 text 类型原样
        assertEquals("\"amount\"", es.filterableColumn("amount", "double"));
        assertEquals("\"dt\"", es.filterableColumn("dt", "date"));
        // 关系库的 mapping 为 null：原样
        assertEquals("\"region\"", es.filterableColumn("region", null));
    }

    @Test
    void 维度分布用GROUP_BY() {
        RenderedSql sql = renderer().dimensionDistribution("orders", "dt", ColumnRef.of("region"), DAY, null);
        assertTrue(sql.sql().contains("GROUP BY"), sql.sql());
        assertTrue(sql.sql().contains("COUNT(*)"), sql.sql());
    }

    @Test
    @DisplayName("月份用嵌套 CONCAT（ES 6.8.6 没有 DATE_FORMAT）")
    void 月份截断用嵌套CONCAT() {
        // 实测 ES 6.8.6：DATE_FORMAT / DATETIME_FORMAT 都不存在，
        // 且 CONCAT 只接受两个参数（三参数报 expects exactly two arguments）
        assertEquals(
                "CONCAT(CONCAT(CAST(YEAR(\"dt\") AS STRING), '-'), CAST(MONTH(\"dt\") AS STRING))",
                es.monthBucket("\"dt\""));
    }

    @Test
    @DisplayName("年份用 SUBSTRING（YEAR 在 GROUP BY 里返回错的年）")
    void 年份用SUBSTRING() {
        // 实测 ES 6.8.6 的 bug：YEAR(dt) 单值返回 2026，
        // 而 GROUP BY YEAR(dt) 返回 2025——两年的数据混在一起还不报错
        assertEquals("SUBSTRING(CAST(\"dt\" AS STRING), 1, 4)", es.yearBucket("\"dt\""));
        assertFalse(es.yearBucket("\"dt\"").contains("YEAR"),
                "YEAR() 在分组里给出错的年份，不能用作分组键");
    }

    @Test
    @DisplayName("时间平移用 INTERVAL 运算符（ES 6.8.6 没有 DATE_ADD）")
    void 时间平移用INTERVAL运算符() {
        // 实测 ES 6.8.6：DATE_ADD / DATETIME_ADD 都不存在
        assertEquals("\"dt\" + INTERVAL 1 DAY", es.addInterval("DAY", "\"dt\"", 1));
        // 负数用减法形式，语义更直白且避免解析问题
        assertEquals("\"dt\" - INTERVAL 7 DAY", es.addInterval("DAY", "\"dt\"", -7));
    }

    @Test
    @DisplayName("时间差用毫秒算术（ES 6.8.6 没有 TIMESTAMPDIFF）")
    void 时间差用毫秒算术() {
        // 实测 ES 6.8.6：TIMESTAMPDIFF 报 Unknown column [SECOND]，
        // DATEDIFF 报 Unknown function
        assertEquals("(CAST(b AS LONG) - CAST(a AS LONG)) / 1000",
                es.timeDiffToNumber("SECOND", "a", "b"));
        assertEquals("(CAST(b AS LONG) - CAST(a AS LONG)) / 86400000",
                es.timeDiffToNumber("DAY", "a", "b"));
    }

    @Test
    @DisplayName("★ 声明了端点要用毫秒（ES 无法 CAST 日期字面量）")
    void 端点用毫秒() {
        assertTrue(es.timeDiffEndpointsInMillis(),
                "ES 不接受 CAST('2026-11-26' AS LONG)，端点必须是毫秒数值");
    }

    @Test
    void 在注册表里能查到() {
        // 注册表里的是**另一个实例**（静态初始化时 new 的），
        // 所以比类型而不是比引用。要锁的性质是"这个类型能被查到"，
        // 而不是"查到的就是我这个对象"
        assertInstanceOf(ElasticsearchDialect.class, SqlDialects.of("ELASTICSEARCH"));
        assertInstanceOf(ElasticsearchDialect.class, SqlDialects.of("elasticsearch"));
        assertInstanceOf(ElasticsearchDialect.class, SqlDialects.of("ES"));
        assertTrue(SqlDialects.supportedTypes().contains("ELASTICSEARCH"));
    }

    @Test
    void 不支持的时间单位明确拒绝() {
        assertThrows(IllegalArgumentException.class,
                () -> es.addInterval("HOUR", "\"dt\"", 1));
    }
}
