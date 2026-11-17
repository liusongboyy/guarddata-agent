package com.liusongboyy.guarddata.engine.profile;

import com.liusongboyy.guarddata.engine.datasource.QueryResult;
import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.QueryExecutor;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect;

import java.util.ArrayList;
import java.util.List;

/**
 * 表画像：一次扫表算出所有列的去重数与空值数。
 *
 * <h2>为什么一条 SQL 算全部列</h2>
 *
 * <p>chatdata 的 {@code ColumnProfiler} 已经踩过这个坑并写在注释里：
 * 一张 20 列的表要发 20 条查询，在慢库上会跑很久。而画像恰恰是接入时
 * 唯一一次真扫表——它的耗时会直接影响"5 分钟内接入"这个目标。
 *
 * <h2>为什么必须带时间分区</h2>
 *
 * <p>ADR-0003：时间分区裁剪是唯一能把成本降到 O(1) 的手段。
 * 画像不带时间条件就是一次全表扫描——数据质量平台最常见的生产事故
 * 是"监控系统拖垮它监控的系统"，而画像是最容易犯这个错的入口。
 *
 * <h2>失败要抛，不能返回空</h2>
 *
 * <p>表不存在、权限不足时抛异常而不是返回空列表。返回空会让
 * "表名拼错"表现为"这张表没有列"，而接入向导里那看起来像"一切正常"。
 *
 * <p>（与 chatdata 的取舍不同：那边画像失败不阻断配置保存，因为它只是 prompt
 * 的补充。这里画像失败意味着接入无法继续——没有列就没有建议检查。）
 */
public final class ColumnProfiler {

    private final QueryExecutor executor;
    private final SqlDialect dialect;

    /**
     * @param dialect 目标数据源的方言。**必须由调用方按 {@code db_type} 给出**——
     *                在 profiler 内部猜一个默认方言的后果是：MySQL 上一切正常，
     *                换成 PostgreSQL 后标识符引用错、列名大小写对不上，
     *                而报错指向"列不存在"，离真实原因很远
     */
    public ColumnProfiler(QueryExecutor executor, SqlDialect dialect) {
        if (executor == null) {
            throw new IllegalArgumentException("执行器不能为空");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("方言不能为空");
        }
        this.executor = executor;
        this.dialect = dialect;
    }

    /**
     * 画像一张表的所有列。
     *
     * @param datasourceId 数据源 id
     * @param schema       所属库；null 用连接默认库
     * @param table        物理表名
     * @param timeColumn   时间列；null 表示全表
     * @param targetDay    目标分区；null 且有 timeColumn 时报错
     * @param columns      要画像的列（列名 + 类型 + 可空 + 主键）
     * @return 每列的画像结果，顺序与 {@code columns} 一致
     */
    public List<ColumnProfile> profile(String datasourceId, String schema, String table,
                                       String timeColumn, java.time.LocalDate targetDay,
                                       List<ColumnSpec> columns) {
        return profileRange(datasourceId, schema, table, timeColumn,
                targetDay, targetDay, columns);
    }

    /**
     * 按**时间范围**画像。
     *
     * <h2>为什么需要范围而不是单日</h2>
     *
     * <p>日增量表一天只有几千行时，{@code region} 这类列在单日内近乎全唯一
     * （100 条记录覆盖 40 个区域），去重率 40% — 而跨一周看是 5%。
     * 两者的维度候选结论完全相反，而单日画像给出的是错的那个。
     *
     * @param fromDay 起始日（含）；null 且有 timeColumn 时报错
     * @param toDay   结束日（含）
     */
    public List<ColumnProfile> profileRange(String datasourceId, String schema, String table,
                                            String timeColumn, java.time.LocalDate fromDay,
                                            java.time.LocalDate toDay,
                                            List<ColumnSpec> columns) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("表名不能为空");
        }
        if (columns == null || columns.isEmpty()) {
            return List.of();
        }

        RenderedSql sql = render(dialect, schema, table, timeColumn, fromDay, toDay, columns);
        QueryResult result;
        try {
            result = executor.execute(datasourceId, sql).result();
        } catch (RuntimeException e) {
            // 表不存在、权限不足、列名拼错都走这里。**不吞**——
            // 见类注释：返回空会让接入向导显示"一切正常"
            throw new ProfileException("表画像失败（%s）：%s".formatted(table, e.getMessage()), e);
        }

        if (result.rowCount() != 1) {
            throw new ProfileException(
                    "画像查询应返回 1 行，实际 %d 行".formatted(result.rowCount()));
        }

        List<Object> row = result.rows().get(0);
        // 每列三个值：COUNT(*) 只查一次在第一个位置，其余每列两个
        if (row.size() != 1 + columns.size() * 2) {
            throw new ProfileException(
                    "画像结果的列数不符：期望 %d，实际 %d"
                            .formatted(1 + columns.size() * 2, row.size()));
        }

        long totalRows = asLong(row.get(0), "total_rows");
        List<ColumnProfile> out = new ArrayList<>(columns.size());
        for (int i = 0; i < columns.size(); i++) {
            ColumnSpec spec = columns.get(i);
            long distinct = asLong(row.get(1 + i * 2), "d" + i);
            long nulls = asLong(row.get(2 + i * 2), "n" + i);
            out.add(new ColumnProfile(spec.name(), spec.dataType(), spec.nullable(),
                    spec.primaryKey(), distinct, nulls, totalRows, List.of()));
        }
        return out;
    }

    /**
     * 渲染画像 SQL。
     *
     * <p>形状：{@code SELECT COUNT(*), COUNT(DISTINCT c1), SUM(c1 IS NULL), ... FROM t WHERE ...}
     *
     * <p>空值数用 {@code SUM(CASE WHEN c IS NULL THEN 1 ELSE 0 END)} 而不是
     * {@code COUNT(*) - COUNT(c)}：后者要两次聚合同一列，而且
     * {@code COUNT(c)} 在 MySQL 上对 {@code TEXT} 类型行为依赖于版本。
     *
     * <p><strong>{@code SUM} 必须包 {@code COALESCE(…, 0)}。</strong>
     * 空表上 {@code SUM} 返回 SQL NULL（没有行可加），而 {@code COUNT} 返回 0。
     * 不包的话空表画像直接抛"n0 是 NULL"——这个错只在真库上出现，
     * 手写的 fake executor 永远不会暴露它。
     */
    RenderedSql render(SqlDialect dialect, String schema, String table, String timeColumn,
                       java.time.LocalDate fromDay, java.time.LocalDate toDay,
                       List<ColumnSpec> columns) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*)");
        for (int i = 0; i < columns.size(); i++) {
            String col = dialect.filterableColumn(
                    columns.get(i).name(), columns.get(i).dataType());
            sql.append(", COUNT(DISTINCT ").append(col).append(")")
                    // 空值数的写法是方言的事：
                    //   关系库 SUM(CASE WHEN ... )，外面包 COALESCE 兜空表
                    //   ES 6.8 不支持 CASE WHEN，用 COUNT(*) - COUNT(col)
                    .append(", ").append(dialect.nullCountExpression(col));
        }
        sql.append(" FROM ").append(schema == null || schema.isBlank()
                ? dialect.quoteIdentifier(table)
                : dialect.quoteQualified(schema + "." + table));

        List<Object> params = new ArrayList<>(2);
        boolean hasTime = timeColumn != null && !timeColumn.isBlank();
        if (hasTime) {
            if (fromDay == null || toDay == null) {
                throw new IllegalArgumentException(
                        "声明了时间列就必须给出时间范围——否则会退化成全表扫描");
            }
            String col = dialect.quoteIdentifier(timeColumn);
            // 左闭右开：与检查执行的时间条件同一判据
            sql.append(" WHERE ").append(col).append(" >= ? AND ").append(col).append(" < ?");
            params.add(fromDay.toString());
            params.add(toDay.plusDays(1).toString());
        }
        return new RenderedSql(sql.toString(), params);
    }

    private static long asLong(Object v, String what) {
        if (v == null) {
            throw new ProfileException("画像结果的 " + what + " 是 NULL");
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new ProfileException("画像结果的 " + what + " 不是整数：" + v, e);
        }
    }

    /**
     * 要画像的一列。
     *
     * @param name       列名（原文）
     * @param dataType   类型（含长度）
     * @param nullable   是否可空
     * @param primaryKey 是否主键
     */
    public record ColumnSpec(String name, String dataType, boolean nullable, boolean primaryKey) {
        public ColumnSpec {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("列名不能为空");
            }
        }
    }

    /** 画像失败。**不要捕获它去返回空结果**——见类注释。 */
    public static class ProfileException extends RuntimeException {
        public ProfileException(String message) {
            super(message);
        }

        public ProfileException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
