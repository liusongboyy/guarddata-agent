package com.liusongboyy.guarddata.engine.datasource;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link QueryResult#scalar()} 的契约。
 *
 * <p>这些断言看似琐碎，但它们锁住的是一件事：**"量不出"与"量出来是 0"必须可区分**。
 * 整个产品的一级原则（GLOSSARY「量不出时不写 0」）就落在这一层——
 * 如果这里把空结果返回成 0.0，上层无论怎么写都会得出"数据健康"的结论。
 */
class QueryResultTest {

    @Test
    void 空结果返回null而不是0() {
        assertNull(QueryResult.empty().scalar());
    }

    @Test
    void 首行为空返回null() {
        QueryResult r = new QueryResult(List.of("v"), List.of(List.of()));
        assertNull(r.scalar());
    }

    @Test
    void 值为SQL_NULL时返回null() {
        QueryResult r = new QueryResult(List.of("v"), List.of(singleNullRow()));
        assertNull(r.scalar());
        assertTrue(r.scalarIsNull());
    }

    @Test
    void 值为0时返回0且不标记为null() {
        QueryResult r = new QueryResult(List.of("v"), List.of(List.of(0)));
        assertEquals(0.0, r.scalar());
        assertFalse(r.scalarIsNull());
    }

    @Test
    void 数值型字符串也能解析() {
        // 某些驱动把 DECIMAL 以字符串返回
        QueryResult r = new QueryResult(List.of("v"), List.of(List.of("1247.38")));
        assertEquals(1247.38, r.scalar(), 1e-9);
    }

    @Test
    void 非数值结果抛异常而不是当0() {
        // 指标表达式写错（选了文本列）时必须报出来，不能悄悄给 0
        QueryResult r = new QueryResult(List.of("v"), List.of(List.of("华东")));
        assertThrows(IllegalStateException.class, r::scalar);
    }

    private static List<Object> singleNullRow() {
        // List.of 不接受 null，用 Arrays.asList
        return java.util.Arrays.asList((Object) null);
    }
}
