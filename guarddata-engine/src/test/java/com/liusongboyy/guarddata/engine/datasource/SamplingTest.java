package com.liusongboyy.guarddata.engine.datasource;

import com.liusongboyy.guarddata.engine.datasource.dialect.MySqlDialect;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 采样谓词。
 *
 * <p>重点是两条「不许」：不许悄悄全量、不许生成猜测的语法。
 */
class SamplingTest {

    private final MySqlDialect mysql = new MySqlDialect();

    @Test
    void 全量采样返回null谓词而不是空串() {
        // 空串会生成 "WHERE ... AND " 这种语法错，报错位置离真实原因很远
        assertNull(Sampling.full().predicate(mysql));
        assertTrue(Sampling.full().isFull());
        assertEquals(1.0, Sampling.full().ratio());
    }

    @Test
    void 按主键取模生成走索引的谓词() {
        String p = new Sampling(Sampling.Mode.HASH_PRIMARY_KEY, 100, "order_id").predicate(mysql);
        assertEquals("MOD(`order_id`, 100) = 0", p);
        assertEquals(0.01, new Sampling(Sampling.Mode.HASH_PRIMARY_KEY, 100, "id").ratio());
    }

    @Test
    void 按主键取模没给主键列直接拒绝() {
        // 给不出主键列时不能静默退化——那会让"按主键采样"变成"随便采样"
        assertThrows(IllegalArgumentException.class,
                () -> new Sampling(Sampling.Mode.HASH_PRIMARY_KEY, 100, null));
        assertThrows(IllegalArgumentException.class,
                () -> new Sampling(Sampling.Mode.HASH_PRIMARY_KEY, 100, "  "));
    }

    @Test
    void TABLESAMPLE不生成语法而是显式拒绝() {
        // 各家 TABLESAMPLE 语法差异大，猜一个的结果是 SQL 报错，
        // 而用户会以为是我们的 bug
        Sampling s = new Sampling(Sampling.Mode.TABLESAMPLE, 100, null);
        assertThrows(UnsupportedOperationException.class, () -> s.predicate(mysql));
    }

    @Test
    void 随机采样用RAND() {
        String p = new Sampling(Sampling.Mode.RANDOM, 200, null).predicate(mysql);
        assertEquals("RAND() < 0.005", p);
    }

    @Test
    void 未知采样方式拒绝而不回落全量() {
        assertThrows(IllegalArgumentException.class, () -> Sampling.parseMode("whatever"));
        assertThrows(IllegalArgumentException.class, () -> Sampling.parseMode(null));
    }
}
