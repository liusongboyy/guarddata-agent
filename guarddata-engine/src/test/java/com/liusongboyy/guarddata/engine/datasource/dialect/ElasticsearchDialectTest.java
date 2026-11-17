package com.liusongboyy.guarddata.engine.datasource.dialect;

import com.liusongboyy.guarddata.engine.check.MetricSqlRenderer;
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
        RenderedSql sql = renderer().distinctCount("orders", "dt", "user_id", DAY, null);
        assertTrue(sql.sql().contains("COUNT(DISTINCT \"user_id\")"), sql.sql());
    }

    @Test
    void 空值率的分母是总行数() {
        RenderedSql sql = renderer().nullRate("orders", "dt", "region", DAY, null);
        assertTrue(sql.sql().contains("COUNT(*)"), sql.sql());
        assertTrue(sql.sql().contains("\"region\" IS NULL"), sql.sql());
    }

    @Test
    void 维度分布用GROUP_BY() {
        RenderedSql sql = renderer().dimensionDistribution("orders", "dt", "region", DAY, null);
        assertTrue(sql.sql().contains("GROUP BY"), sql.sql());
        assertTrue(sql.sql().contains("COUNT(*)"), sql.sql());
    }

    @Test
    void 月份截断用DATE_FORMAT() {
        // ES 的 DATE_FORMAT 与 MySQL 同一个模式语言
        assertEquals("DATE_FORMAT(\"dt\", '%Y-%m')", es.monthBucket("\"dt\""));
    }

    @Test
    void 年份用YEAR函数() {
        assertEquals("YEAR(\"dt\")", es.yearBucket("\"dt\""));
    }

    @Test
    void 时间平移用DATE_ADD() {
        assertEquals("DATE_ADD(\"dt\", INTERVAL 1 DAY)", es.addInterval("DAY", "\"dt\"", 1));
        assertEquals("DATE_ADD(\"dt\", INTERVAL -7 DAY)", es.addInterval("DAY", "\"dt\"", -7));
    }

    @Test
    void 时间差用TIMESTAMPDIFF() {
        assertEquals("TIMESTAMPDIFF(SECOND, a, b)", es.timeDiffToNumber("SECOND", "a", "b"));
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
