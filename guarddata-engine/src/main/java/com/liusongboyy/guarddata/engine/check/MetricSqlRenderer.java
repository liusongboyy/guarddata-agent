package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.datasource.RenderedSql;
import com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 把指标渲染成可执行的 SQL。**系统是唯一生成时间条件的作者。**
 *
 * <h2>时间窗口由系统注入，人不能覆盖（ADR-0005）</h2>
 *
 * <p>这是整个渲染器存在的首要理由。如果让人在 {@code filter} 里写时间条件，
 * 一句 {@code dt < '2020-01-01'} 会让检查永远查空，而状态显示 {@code PASS}——
 * 数据"健康"得很，只是根本没查。所以时间条件只在这里生成，
 * 且用参数而不是字面量。
 *
 * <h2>左闭右开</h2>
 *
 * <p>{@code >= start AND < end}。闭区间会在分区边界上重复计入（或漏掉），
 * 而且各库行为一致地"看起来对"——错误方向是数值偏大，
 * 而偏大 1 行的异常在 100 万行的表上永远看不出来。
 *
 * <h2>为什么 {@code freshness} 不用 {@code NOW()}</h2>
 *
 * <p>补跑历史分区时 {@code NOW()} 会算出"延迟 400 天"的荒谬结论。
 * 基准必须是业务时间（分区右边界），由参数注入。
 *
 * <h2>标识符一律走方言引用</h2>
 *
 * <p>见 {@link SqlDialect#quoteQualified}：不加引号时同一份元数据在
 * MySQL / PostgreSQL / Oracle 上会解析成三个不同的名字。
 */
public final class MetricSqlRenderer {

    private final SqlDialect dialect;

    public MetricSqlRenderer(SqlDialect dialect) {
        if (dialect == null) {
            throw new IllegalArgumentException("方言不能为空");
        }
        this.dialect = dialect;
    }

    /** 表行数。 */
    public RenderedSql rowCount(String table, String timeColumn, LocalDate targetDay,
                                String samplePredicate) {
        return aggregate("COUNT(*)", table, timeColumn, targetDay, samplePredicate);
    }

    /**
     * 列空值率。
     *
     * <p>分母是 {@code COUNT(*)} 而不是 {@code COUNT(col)}——后者会把
     * NULL 行排除，算出 0%（看起来完美，实际全是空值）。
     */
    public RenderedSql nullRate(String table, String timeColumn, ColumnRef column,
                                LocalDate targetDay, String samplePredicate) {
        String col = dialect.filterableColumn(column.name(), column.type());
        // 空值数表达式是方言的事：ES 不支持 CASE WHEN，用 COUNT 相减
        return aggregate(
                dialect.nullCountExpression(col) + " / COUNT(*)",
                table, timeColumn, targetDay, samplePredicate);
    }

    /** 列唯一值数。 */
    public RenderedSql distinctCount(String table, String timeColumn, ColumnRef column,
                                     LocalDate targetDay, String samplePredicate) {
        String col = dialect.filterableColumn(column.name(), column.type());
        return aggregate("COUNT(DISTINCT %s)".formatted(col),
                table, timeColumn, targetDay, samplePredicate);
    }

    /**
     * 数据延迟（秒）：目标分区结束时间 − 时间列最大值。
     *
     * <p>参数里带目标分区右边界。用 {@code NOW()} 会让补跑历史分区
     * 得到"延迟 400 天"的荒谬结论。
     *
     * <p>时间列为空（表里一行都没有）时返回 NULL——它不是 0 秒延迟，
     * 是"没有数据"。上层要能把 NULL 转成 {@code ERROR} 而不是 {@code PASS}。
     */
    /**
     * @param targetDay 目标分区的**右边界**（即业务时间的上界），与时间列最大值比较
     */
    public RenderedSql freshnessSeconds(String table, String timeColumn, LocalDate targetDay) {
        return freshnessSeconds(table, null, timeColumn, targetDay);
    }

    /**
     * @param schema 可为 null
     *
     * <p>**刻意只有一个接受目标分区的方法。** 早先还写过一个接受
     * {@code String targetDay} 的重载，结果两个相邻签名能让"时间列"与"目标日期"
     * 互相误传——参数类型都是 String 时编译器不管，运行时报
     * {@code DateTimeParseException}，而错误信息指向日期格式而不是传错位置的实参。
     */
    public RenderedSql freshnessSeconds(String table, String schema, String timeColumn,
                                        LocalDate targetDay) {
        if (timeColumn == null || timeColumn.isBlank()) {
            throw new IllegalArgumentException(
                    "数据延迟检查必须声明时间列——没有时间列就算不出延迟");
        }
        if (targetDay == null) {
            throw new IllegalArgumentException("数据延迟检查必须给出目标分区");
        }
        String col = dialect.quoteIdentifier(timeColumn);

        // **端点格式按方言决定。**
        //
        // 关系库把日期当字符串传入（`TIMESTAMPDIFF(SECOND, MAX(dt), '2026-11-26')`）；
        // 而 ES 不能把日期字面量转成时间戳，只能传毫秒数值——
        // 见 SqlDialect#timeDiffEndpointsInMillis 的说明。
        Object endPoint = dialect.timeDiffEndpointsInMillis()
                // 分区右边界是当天 00:00:00，用 UTC 毫秒与 ES 的 CAST 口径一致
                ? (Object) targetDay.atStartOfDay(java.time.ZoneOffset.UTC)
                        .toInstant().toEpochMilli()
                : targetDay.toString();

        // 延迟秒数交给数据库算差值，语言中立：各家 timeDiffToNumber 都能算
        String diff = dialect.timeDiffToNumber("SECOND",
                "MAX(" + col + ")", "?");
        List<Object> params = new ArrayList<>(2);
        params.add(endPoint);
        params.add(targetDay.toString());
        // **必须限定到目标分区之内。**
        //
        // 不加过滤时 MAX 取的是全表最新时间，而目标时间是历史分区——
        // 补跑过去某天会算出**负数延迟**（实测：-86400 秒），
        // 而负数在判定里是"极其新鲜"，比异常更糟：它看起来完全正常。
        //
        // 过滤条件是 `< targetDay`（右开），与其余指标的左闭右开一致：
        // 目标分区的数据落在 [targetDay-1, targetDay) 内，
        // 而"该分区最晚到达的记录"就是不晚于 targetDay 的最大值。
        return new RenderedSql(
                "SELECT %s FROM %s WHERE %s < ?".formatted(diff, tableRef(schema, table), col),
                params);
    }

    /** 枚举值集合。返回多行，不是单值。 */
    public RenderedSql enumSet(String table, String timeColumn, ColumnRef column,
                               LocalDate targetDay, String samplePredicate) {
        String col = dialect.filterableColumn(column.name(), column.type());
        StringBuilder sql = new StringBuilder("SELECT DISTINCT ")
                .append(col).append(" AS v FROM ").append(dialect.quoteIdentifier(table));
        List<Object> params = new ArrayList<>(2);
        appendWhere(sql, params, timeColumn, targetDay, samplePredicate);
        sql.append(" AND ").append(col).append(" IS NOT NULL ORDER BY v");
        return new RenderedSql(sql.toString(), params);
    }

    /**
     * 人写的 SQL 表达式（ADR-0005）。**已过 MetricExpressionValidator 的四道闸门。**
     *
     * <h2>时间条件仍然由系统注入</h2>
     *
     * <p>表达式与 filter 都只是片段，拼进系统生成的
     * {@code SELECT <expr> AS v FROM <table> WHERE <时间条件> AND (<filter>)}。
     * 所以人**无法**覆盖时间窗口——这正是 ADR-0005 第三条闸门要保证的事。
     *
     * @param expression 聚合表达式，如 {@code SUM(amount) / COUNT(DISTINCT user_id)}
     * @param filter     附加过滤条件，如 {@code status = 'PAID'}；可为 null
     */
    public RenderedSql expression(String table, String timeColumn, String expression,
                                  String filter, LocalDate targetDay, String samplePredicate) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("指标表达式不能为空");
        }
        StringBuilder sql = new StringBuilder("SELECT (")
                .append(expression).append(") AS v FROM ")
                .append(dialect.quoteIdentifier(table));
        List<Object> params = new ArrayList<>(2);
        appendWhere(sql, params, timeColumn, targetDay, samplePredicate);
        if (filter != null && !filter.isBlank()) {
            // 人的 filter 用括号包住再用 AND 连接：不加括号时
            // `a = 1 OR b = 2` 会把时间条件也放大到 OR 的另一支
            sql.append(" AND (").append(filter).append(")");
        }
        return new RenderedSql(sql.toString(), params);
    }

    /**
     * 按维度分组的两期分布。归因 L2 用。
     *
     * <p>返回的值是**行数占比**，不是绝对量——Adtributor 比的是结构变化，
     * 而绝对量的变化已经由 EP 回答。用行数而不是指标值，是因为维度下钻
     * 第一层问的是"哪个切片的记录数变了"，那与指标口径无关
     * （不同指标的口径可能不同，而记录数不会）。
     *
     * <p>NULL 分组被显式命名为 {@code (NULL)}：它是一个有意义的取值
     * （"未知"），而 MySQL 的 GROUP BY 会把 NULL 单独成组。
     * 用 SQL 的 COALESCE 而不是在 Java 里补，避免多一次内存扫描。
     */
    public RenderedSql dimensionDistribution(String table, String timeColumn,
                                             ColumnRef dimension,
                                             LocalDate targetDay, String samplePredicate) {
        String dim = dialect.filterableColumn(dimension.name(), dimension.type());
        String dimExpr = "COALESCE(CAST(" + dim + " AS CHAR), '(NULL)')";
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(dimExpr).append(" AS dim_value, COUNT(*) AS cnt FROM ")
                .append(dialect.quoteIdentifier(table));
        List<Object> params = new ArrayList<>(2);
        appendWhere(sql, params, timeColumn, targetDay, samplePredicate);
        sql.append(" GROUP BY ").append(dimExpr)
                .append(" ORDER BY cnt DESC");
        return new RenderedSql(sql.toString(), params);
    }

    /**
     * 交叉下钻：在**父切片的内部**按子维度分组。归因 L3 用。
     *
     * <h2>与 {@link #dimensionDistribution} 的区别</h2>
     *
     * <p>那个查整张表按一个维度分组；这个多一层父维度的过滤——
     * 「华东内部的渠道分布」而不是「全国的渠道分布」。
     *
     * <h2>父维度的取值怎么进 SQL</h2>
     *
     * <p>用参数绑定（{@code ?}），不是字符串拼接。取值来自 L2 的结论，
     * 虽然不直接来自用户输入，但它源自数据本身——一个含引号或
     * 括号的取值（比如某个商品的名称）就能把 SQL 拆坏。
     * 参数绑定让那个问题不存在。
     *
     * @param parentValues 父切片选中的取值集合；**不得为空**
     */
    public RenderedSql crossDistribution(String table, String timeColumn,
                                         ColumnRef parentDimension, List<String> parentValues,
                                         ColumnRef childDimension,
                                         LocalDate targetDay, String samplePredicate) {
        if (parentValues == null || parentValues.isEmpty()) {
            throw new IllegalArgumentException(
                    "交叉下钻必须给出父切片的取值——空集合会退化成全表分布");
        }
        String parent = dialect.filterableColumn(parentDimension.name(),
                parentDimension.type());
        String child = dialect.filterableColumn(childDimension.name(), childDimension.type());
        String childExpr = "COALESCE(CAST(" + child + " AS CHAR), '(NULL)')";

        StringBuilder sql = new StringBuilder("SELECT ")
                .append(childExpr).append(" AS dim_value, COUNT(*) AS cnt FROM ")
                .append(dialect.quoteIdentifier(table));

        List<Object> params = new ArrayList<>(2 + parentValues.size());
        appendWhere(sql, params, timeColumn, targetDay, samplePredicate);

        // 父维度条件。appendWhere 可能没输出 WHERE（快照表无采样时），
        // 所以要自己判断该用 WHERE 还是 AND
        boolean hasWhere = sql.indexOf(" WHERE ") >= 0;
        sql.append(hasWhere ? " AND " : " WHERE ")
                .append(parent).append(" IN (");
        for (int i = 0; i < parentValues.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append('?');
            params.add(parentValues.get(i));
        }
        sql.append(')');

        sql.append(" GROUP BY ").append(childExpr).append(" ORDER BY cnt DESC");
        return new RenderedSql(sql.toString(), params);
    }

    /**
     * 通用聚合。
     *
     * @param aggregateExpr 已经是合法 SQL 的聚合表达式；各方法自己负责其中的标识符引用
     */
    private RenderedSql aggregate(String aggregateExpr, String table, String timeColumn,
                                  LocalDate targetDay, String samplePredicate) {
        StringBuilder sql = new StringBuilder("SELECT ")
                .append(aggregateExpr).append(" AS v FROM ")
                .append(dialect.quoteIdentifier(table));
        List<Object> params = new ArrayList<>(2);
        appendWhere(sql, params, timeColumn, targetDay, samplePredicate);
        return new RenderedSql(sql.toString(), params);
    }

    /**
     * 追加 WHERE。
     *
     * <p>时间条件与采样谓词用 {@code AND} 连接。全量时只出时间条件；
     * 快照表（{@code timeColumn=null}）时没有 WHERE——
     * 但采样谓词仍然要加，否则快照表无法采样。
     */
    private void appendWhere(StringBuilder sql, List<Object> params,
                             String timeColumn, LocalDate targetDay, String samplePredicate) {
        boolean hasTime = timeColumn != null && !timeColumn.isBlank();
        boolean hasSample = samplePredicate != null && !samplePredicate.isBlank();

        if (hasTime && targetDay == null) {
            // 有时间列却不给目标分区：调用方以为有时间列，配置不一致。
            // 静默不加条件会变成全表扫描，而那是 ADR-0003 明令禁止的
            throw new IllegalArgumentException("声明了时间列就必须给出目标分区");
        }
        if (!hasTime && targetDay != null) {
            // 反过来的不一致：给了目标分区却没声明时间列。
            // 静默忽略会让调用方以为按分区查了，而实际是全表——
            // 症状是"检查越来越慢"，几个月后才有人发现
            throw new IllegalArgumentException(
                    "给了目标分区却未声明时间列：调用方以为有时间列，配置不一致");
        }
        if (!hasTime && !hasSample) {
            return;
        }

        sql.append(" WHERE ");
        boolean first = true;
        if (hasTime) {
            String col = dialect.quoteIdentifier(timeColumn);
            // 左闭右开
            sql.append(col).append(" >= ? AND ").append(col).append(" < ?");
            params.add(targetDay.toString());
            params.add(targetDay.plusDays(1).toString());
            first = false;
        }
        if (hasSample) {
            if (!first) {
                sql.append(" AND ");
            }
            sql.append(samplePredicate);
        }
    }

    private String tableRef(String schema, String table) {
        if (schema == null || schema.isBlank()) {
            return dialect.quoteIdentifier(table);
        }
        return dialect.quoteQualified(schema + "." + table);
    }
}
