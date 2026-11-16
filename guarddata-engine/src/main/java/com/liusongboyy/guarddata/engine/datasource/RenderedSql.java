package com.liusongboyy.guarddata.engine.datasource;

import java.util.List;

/**
 * 一条可执行的 SQL 及其参数。
 *
 * <h2>为什么执行入口只接受它，不接受裸字符串</h2>
 *
 * <p>本 record 在构造期断言「占位符数量 == 参数数量」。而裸字符串没有这个保证，
 * 参数错位是这类代码最隐蔽的缺陷——不报错、不崩溃，只是把值绑到了错误的位置，
 * 于是算出来的指标值是错的。而错指标值的下游是：基线污染、判定错误、
 * 告警说"数据异常"而实际是我们自己算错了。
 *
 * <h2>为什么比问数版少了 columns 与 tableAlias</h2>
 *
 * <p>问数的消费方是表格与图表，需要知道输出列的顺序与脱敏状态。
 * 数据质量的每个指标都是**单值**（`SELECT COUNT(*) ...` → 一个数），
 * 不存在"多列结果"这个概念。多一个用不到的字段，就会诱使调用方
 * 按它分支，而那条分支永远没人测。
 *
 * @param sql    含 {@code ?} 占位符的 SQL
 * @param params 与占位符一一对应的绑定值
 */
public record RenderedSql(String sql, List<Object> params) {

    public RenderedSql {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        params = params == null ? List.of() : List.copyOf(params);

        long placeholders = sql.chars().filter(c -> c == '?').count();
        if (placeholders != params.size()) {
            throw new IllegalStateException(
                    "SQL 占位符数量(%d)与参数数量(%d)不一致——这是渲染器的缺陷，拒绝产出"
                            .formatted(placeholders, params.size()));
        }
    }

    public static RenderedSql of(String sql) {
        return new RenderedSql(sql, List.of());
    }

    /**
     * 展示与审计用的 SQL：把参数内联成字面量。
     *
     * <p><strong>本方法的结果不是执行语句。</strong>拿它去执行等于放弃注入防护。
     * 它存在的唯一理由是：审计里 {@code WHERE dt >= ? AND dt < ?} 回答不了
     * "这次检查实际查了哪一天"——而那恰恰是排查"为什么没报异常"时第一个要看的东西。
     *
     * <p>命名用 {@code display} 而不是 {@code inline}，就是为了让误用在 review 时能被看见。
     */
    public String displaySql() {
        if (params.isEmpty()) {
            return sql;
        }
        StringBuilder sb = new StringBuilder(sql.length() + params.size() * 16);
        int next = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '?' && next < params.size()) {
                sb.append(literal(params.get(next++)));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String literal(Object v) {
        if (v == null) {
            return "NULL";
        }
        if (v instanceof Number || v instanceof Boolean) {
            return String.valueOf(v);
        }
        String s = String.valueOf(v);
        return "'" + s.replace("\\", "\\\\").replace("'", "''") + "'";
    }
}
