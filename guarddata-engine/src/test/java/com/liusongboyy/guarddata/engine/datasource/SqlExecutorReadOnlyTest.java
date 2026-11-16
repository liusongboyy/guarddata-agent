package com.liusongboyy.guarddata.engine.datasource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 只读闸门。
 *
 * <p>这是纵深的第二道（第一道在渲染器）。它存在的理由是"渲染器的一个 bug
 * 不该变成一次写操作"。
 */
class SqlExecutorReadOnlyTest {

    @Test
    void 接受SELECT与WITH() {
        assertNull(SqlExecutor.rejectUnsafe("SELECT COUNT(*) FROM t"));
        assertNull(SqlExecutor.rejectUnsafe("  select 1"));
        assertNull(SqlExecutor.rejectUnsafe("WITH x AS (SELECT 1) SELECT * FROM x"));
    }

    @Test
    void 拒绝写操作() {
        assertNotNull(SqlExecutor.rejectUnsafe("DELETE FROM t"));
        assertNotNull(SqlExecutor.rejectUnsafe("UPDATE t SET a=1"));
        assertNotNull(SqlExecutor.rejectUnsafe("DROP TABLE t"));
        assertNotNull(SqlExecutor.rejectUnsafe("INSERT INTO t VALUES (1)"));
    }

    @Test
    void 拒绝多语句() {
        // 分号后接第二条语句是典型的注入形态
        assertNotNull(SqlExecutor.rejectUnsafe("SELECT 1; DROP TABLE t"));
        assertNotNull(SqlExecutor.rejectUnsafe("SELECT 1;SELECT 2"));
    }

    @Test
    void 允许结尾单个分号() {
        assertNull(SqlExecutor.rejectUnsafe("SELECT 1;"));
        assertNull(SqlExecutor.rejectUnsafe("SELECT 1;  "));
    }

    @Test
    void 拒绝空SQL() {
        assertNotNull(SqlExecutor.rejectUnsafe(""));
        assertNotNull(SqlExecutor.rejectUnsafe("   "));
        assertNotNull(SqlExecutor.rejectUnsafe(null));
    }
}
