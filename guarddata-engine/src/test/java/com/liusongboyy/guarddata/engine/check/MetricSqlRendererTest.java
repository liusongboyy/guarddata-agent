package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.check.ColumnRef;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.dialect.MySqlDialect;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 指标 SQL 渲染。
 *
 * <p>这个类锁住的是 ADR-0003 的核心约束：**时间窗口由系统注入，人不能覆盖**。
 * 渲染器是唯一生成 {@code WHERE dt >= ? AND dt < ?} 的地方，
 * 所以它有责任保证：
 *
 * <ul>
 *   <li>时间条件一定在最外层，且用参数而不是字面量（可审计、无注入）</li>
 *   <li>采样谓词与时间条件下 AND 连接</li>
 *   <li>返回的 {@link RenderedSql} 占位符数量与参数数量一致</li>
 * </ul>
 *
 * <p>用真方言而不是字符串拼接，是因为标识符引用（反引号 / 双引号）与
 * 大小写折叠在不同库上不同——手拼一定会错。
 */
@DisplayName("指标 SQL 渲染")
class MetricSqlRendererTest {

    private final MySqlDialect mysql = new MySqlDialect();
    private final LocalDate DAY = LocalDate.of(2026, 11, 14);

    private MetricSqlRenderer renderer() {
        return new MetricSqlRenderer(mysql);
    }

    @Test
    void 行数检查的时间条件在参数里() {
        RenderedSql sql = renderer().rowCount("orders", "dt", DAY, null);

        assertTrue(sql.sql().contains("COUNT(*)"), sql.sql());
        // 时间必须走占位符：字面量会让审计表里看不出查了哪天，也无法复用执行计划
        assertTrue(sql.sql().contains("`dt` >="), "时间列要被引用：" + sql.sql());
        assertEquals(2, sql.params().size(), "起止各一个参数：" + sql.params());
        assertEquals("2026-11-14", sql.params().get(0));
        assertEquals("2026-11-15", sql.params().get(1), "左闭右开：<= 会让跨日的数据重复计入");
    }

    @Test
    void 占位符数量与参数数量必须一致() {
        // RenderedSql 构造期就会断言这条，这里只是确认渲染器不会产出不一致的东西
        RenderedSql sql = renderer().nullRate("orders", "dt", ColumnRef.of("region"), DAY, null);
        long placeholders = sql.sql().chars().filter(c -> c == '?').count();
        assertEquals(placeholders, sql.params().size());
    }

    @Test
    void 空值率的分母是总行数不是非空行数() {
        // 写成 COUNT(region)/COUNT(*) 或 AVG(region IS NULL) 都对，
        // 但绝不能是 SUM(col IS NULL)/COUNT(col)（分母错成非空行数）
        String s = renderer().nullRate("orders", "dt", ColumnRef.of("region"), DAY, null).sql();
        assertTrue(s.contains("COUNT(*)"), "分母必须是总行数：" + s);
    }

    @Test
    void 采样谓词与时间条件用AND连接() {
        RenderedSql sql = renderer().rowCount("orders", "dt", DAY, "MOD(`id`, 100) = 0");
        assertTrue(sql.sql().contains("AND"), sql.sql());
        assertTrue(sql.sql().contains("MOD(`id`, 100) = 0"), sql.sql());
        // 采样谓词不加参数，所以总参数数仍为 2
        assertEquals(2, sql.params().size());
    }

    @Test
    void 表名与列名走方言引用() {
        RenderedSql sql = renderer().nullRate("orders", "dt", ColumnRef.of("region"), DAY, null);
        assertTrue(sql.sql().contains("`orders`"), sql.sql());
        assertTrue(sql.sql().contains("`region`"), sql.sql());
    }

    @Test
    void 无时间列的纯快照表不加时间条件() {
        // is_snapshot 的表：ADR-0003 允许，但接入向导要给出成本告警。
        // 渲染器只管不生成时间条件，不重复警告
        RenderedSql sql = renderer().rowCount("snapshots", null, null, null);
        assertFalse(sql.sql().contains(">="), "无时间列时不该有范围条件：" + sql.sql());
        assertTrue(sql.params().isEmpty());
    }

    @Test
    void 唯一值数走COUNT_DISTINCT() {
        RenderedSql sql = renderer().distinctCount("orders", "dt", ColumnRef.of("order_no"), DAY, null);
        assertTrue(sql.sql().contains("COUNT(DISTINCT"), sql.sql());
        assertTrue(sql.sql().contains("`order_no`"), sql.sql());
        assertEquals(2, sql.params().size());
    }

    @Test
    void 数据延迟用时间列的MAX与目标分区之差() {
        RenderedSql sql = renderer().freshnessSeconds("orders", "dt", DAY);
        assertTrue(sql.sql().toUpperCase().contains("MAX"), sql.sql());
        assertTrue(sql.sql().contains("`dt`"), sql.sql());
        // 延迟要跟什么比？业务时间（分区边界）——由参数注入，不是 NOW()。
        // 用 NOW() 会让补跑历史分区得到"延迟 400 天"的荒谬结论
        assertFalse(sql.sql().toUpperCase().contains("NOW()"),
                "不能用 NOW()：补跑历史分区时会算出荒谬的延迟：" + sql.sql());
        assertFalse(sql.params().isEmpty(), "目标时间要作为参数注入");
    }

    @Test
    void 数据延迟必须限定在目标分区之内() {
        // 不加过滤时 MAX 取全表最新时间，而目标是历史分区 → 算出负数延迟。
        // 实测补跑昨天：-86400 秒。负数在判定里是"极其新鲜"，
        // 比异常更糟——它看起来完全正常
        RenderedSql sql = renderer().freshnessSeconds("orders", "dt", DAY);
        assertTrue(sql.sql().contains("WHERE"), "必须带时间范围，否则补跑历史分区会算出负数");
        assertTrue(sql.sql().contains("< ?"), "右开：目标分区之前的数据才算到达：" + sql.sql());
        assertEquals(2, sql.params().size(), "目标时间出现两次（差值基准 + 过滤上界）");
    }

    @Test
    void 枚举值集合取DISTINCT加排序() {
        RenderedSql sql = renderer().enumSet("orders", "dt", ColumnRef.of("status"), DAY, null);
        assertTrue(sql.sql().toUpperCase().contains("DISTINCT"), sql.sql());
        assertTrue(sql.sql().toUpperCase().contains("ORDER BY"), "排序让结果可比较：" + sql.sql());
    }

    @Test
    void 时间条件用左闭右开() {
        // 闭区间会在分区边界上重复计入或漏掉，且各库行为一致地"看起来对"
        RenderedSql sql = renderer().rowCount("orders", "dt", DAY, null);
        String s = sql.sql();
        assertTrue(s.contains(">= ?"), s);
        assertTrue(s.contains("< ?"), s);
        assertFalse(s.contains("<= ?"), "右边界必须是开区间：" + s);
    }

    @Test
    void 缺少时间列但给了目标日期直接拒绝() {
        // 这是配置不一致：调用方以为有时间列
        assertThrows(IllegalArgumentException.class,
                () -> renderer().rowCount("orders", null, DAY, null));
        assertThrows(IllegalArgumentException.class,
                () -> renderer().rowCount("orders", "dt", null, null));
    }
}
