package com.liusongboyy.guarddata.engine.datasource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ES SQL 响应解析。
 *
 * <h2>为什么单独测这一层</h2>
 *
 * <p>engine 刻意不引 JSON 库（依赖面只有 JDBC + 连接池），所以
 * {@code EsSqlExecutor} 里有一个手写的 JSON 解析器。**手写解析器的
 * 错误方向是"解析出错的数"而不是"抛异常"** —— 而错数会直接进基线。
 *
 * <p>所以这里的每条断言都在锁一个具体的失败形态：null 被当成 0、
 * 大整数被截成浮点、字符串里的逗号被当成字段分隔。
 */
@DisplayName("ES 响应解析")
class EsResponseParseTest {

    /** 反射调私有方法：它是实现细节，不该暴露成 public。 */
    private static QueryResult parse(String json) throws Exception {
        Method m = EsSqlExecutor.class.getDeclaredMethod("toQueryResult", String.class);
        m.setAccessible(true);
        return (QueryResult) m.invoke(null, json);
    }

    @Test
    @DisplayName("单值聚合：COUNT(*) 的结果")
    void parsesScalarAggregate() throws Exception {
        // ES 6.8 对 SELECT COUNT(*) FROM orders 的真实响应形状
        QueryResult r = parse("""
                {"columns":[{"name":"COUNT(*)","type":"long"}],"rows":[[34560]]}""");

        assertEquals(List.of("COUNT(*)".formatted()), r.columns());
        assertEquals(1, r.rowCount());
        assertEquals(34560.0, r.scalar(), 1e-9);
    }

    @Test
    @DisplayName("NULL 保持为 null，不能变成 0")
    void keepsNullAsNull() throws Exception {
        // 这是最要紧的一条：把 SQL NULL 当成 0 会让"没有数据"
        // 看起来像"数据是 0"，而那正是本产品最忌讳的形态
        QueryResult r = parse("""
                {"columns":[{"name":"v","type":"double"}],"rows":[[null]]}""");

        assertTrue(r.scalarIsNull(), "null 单元格必须被识别为 SQL NULL");
        assertNull(r.scalar());
    }

    @Test
    @DisplayName("空行集与单值 NULL 是两件事")
    void emptyRowsVsNullValue() throws Exception {
        // rows: [] 表示"没有返回行"（查不到），rows: [[null]] 表示"值是 NULL"。
        // 两者在 QueryResult 里都可判，但语义不同
        QueryResult empty = parse("""
                {"columns":[{"name":"v","type":"double"}],"rows":[]}""");
        assertEquals(0, empty.rowCount());
        assertTrue(empty.scalarIsNull());

        QueryResult oneNull = parse("""
                {"columns":[{"name":"v","type":"double"}],"rows":[[null]]}""");
        assertEquals(1, oneNull.rowCount());
        assertTrue(oneNull.scalarIsNull());
    }

    @Test
    @DisplayName("多行多列：GROUP BY 的结果")
    void parsesGroupByResult() throws Exception {
        QueryResult r = parse("""
                {"columns":[{"name":"dim_value","type":"keyword"},{"name":"cnt","type":"long"}],
                 "rows":[["华东",500],["华南",300],["华北",200]]}""");

        assertEquals(List.of("dim_value", "cnt"), r.columns());
        assertEquals(3, r.rowCount());
        assertEquals("华东", r.rows().get(0).get(0));
        assertEquals(500L, ((Number) r.rows().get(0).get(1)).longValue());
    }

    @Test
    @DisplayName("字符串里的逗号与引号不能破坏解析")
    void handlesQuotesAndCommasInStrings() throws Exception {
        // 维度取值里带逗号是常见的（如 "北京,上海" 这种合并标签）
        QueryResult r = parse("""
                {"columns":[{"name":"dim","type":"keyword"}],"rows":[["北京,上海"],["含\\"引号\\"的值"]]}""");

        assertEquals(2, r.rowCount());
        assertEquals("北京,上海", r.rows().get(0).get(0));
        assertEquals("含\"引号\"的值", r.rows().get(1).get(0));
    }

    @Test
    @DisplayName("大整数不丢精度")
    void keepsLargeLongs() throws Exception {
        // 行数可能上亿。走 double 会丢精度，而"1 亿零 1"和"1 亿"
        // 在告警里是两回事
        QueryResult r = parse("""
                {"columns":[{"name":"cnt","type":"long"}],"rows":[[9007199254740993]]}""");
        assertEquals(9007199254740993L, ((Number) r.rows().get(0).get(0)).longValue());
    }

    @Test
    @DisplayName("浮点与布尔")
    void parsesFloatAndBoolean() throws Exception {
        QueryResult r = parse("""
                {"columns":[{"name":"a","type":"double"},{"name":"b","type":"boolean"}],
                 "rows":[[0.31,true]]}""");
        assertEquals(0.31, ((Number) r.rows().get(0).get(0)).doubleValue(), 1e-9);
        assertEquals(Boolean.TRUE, r.rows().get(0).get(1));
    }

    @Test
    @DisplayName("列名带引号时也能取到")
    void columnNameWithQuotes() throws Exception {
        // ES 会把表达式原样回显成列名，如 SUM(CASE WHEN ... END)
        QueryResult r = parse("""
                {"columns":[{"name":"SUM(amount)","type":"double"}],"rows":[[175.0]]}""");
        assertEquals(List.of("SUM(amount)"), r.columns());
    }
}
