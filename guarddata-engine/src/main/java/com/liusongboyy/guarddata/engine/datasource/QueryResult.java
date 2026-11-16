package com.liusongboyy.guarddata.engine.datasource;

import java.util.List;

/**
 * 一次查询的结果。
 *
 * <p>与问数版同样「不带列类型」：消费方要的是"列名 + 值"。
 * 带上 JDBC 类型会诱使调用方按类型分支，而那些分支最终都要转成字符串展示。
 *
 * @param columns 列名，顺序与每行一致
 * @param rows    数据行；每行长度等于 {@code columns.size()}
 */
public record QueryResult(List<String> columns, List<List<Object>> rows) {

    public QueryResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
    }

    public static QueryResult empty() {
        return new QueryResult(List.of(), List.of());
    }

    public int rowCount() {
        return rows.size();
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /**
     * 取单值。
     *
     * <p>数据质量的每个指标都是单值，所以这个方法会被大量调用——
     * 而它的失败形态必须明确：不是 0，是 null。
     *
     * <p><strong>返回 {@code Double} 而不是 {@code double}。</strong>空结果返回 0
     * 会与"真实值为 0"混为一谈，而那正是本项目最忌讳的形态
     * （见 GLOSSARY：量不出时不写 0）。
     *
     * @return 无行、或首行为空时返回 {@code null}
     */
    public Double scalar() {
        if (rows.isEmpty()) {
            return null;
        }
        List<Object> row = rows.get(0);
        if (row == null || row.isEmpty()) {
            return null;
        }
        return toDouble(row.get(0));
    }

    /** 单值是否为 SQL NULL。真值为 NULL 与"没查到"是两件事。 */
    public boolean scalarIsNull() {
        return rows.isEmpty() || rows.get(0) == null || rows.get(0).isEmpty()
                || rows.get(0).get(0) == null;
    }

    private static Double toDouble(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            // 指标列不是数值：这是指标表达式写错了，不能当 0
            throw new IllegalStateException("指标结果不是数值：" + v);
        }
    }
}
