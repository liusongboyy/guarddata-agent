package com.liusongboyy.guarddata.engine.datasource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 执行渲染好的 SQL。
 *
 * <h2>只接受 {@link RenderedSql}，不接受裸 SQL 字符串</h2>
 *
 * <p>理由见 {@link RenderedSql}：参数错位不报错，只是算出来的值不对。
 *
 * <h2>三层防护</h2>
 *
 * <ol>
 *   <li><strong>只读</strong>——执行前再校验一次首关键字。渲染器本该只产出 SELECT，
 *       但这是纵深防御：渲染器的一个 bug 不该变成一次写操作</li>
 *   <li><strong>行数上限</strong>——{@code setMaxRows}。大结果集会打爆内存与网络</li>
 *   <li><strong>查询超时</strong>——{@code setQueryTimeout}。慢查询会占住连接直到池耗尽</li>
 * </ol>
 *
 * <h2>超时默认 120 秒，比问数版（30 秒）长</h2>
 *
 * <p>问数的查询前面坐着一个人，30 秒没结果他已经在怀疑系统挂了。
 * 数据质量的检查是后台任务，没有人在等——但也不能无限期挂着：
 * 一条检查跑 10 分钟会占住调度槽位，让后面的检查全部延迟。
 * 120 秒是"聚合查询在采样模式下足够、全量模式下也不会太久"的折中。
 *
 * <h2>执行元数据必须回传</h2>
 *
 * <p>{@link Execution} 带上耗时与扫描行数。理由不是"顺手记一下"：
 * 数据质量平台最常见的生产事故是**监控系统拖垮它监控的系统**，
 * 而判断"这条检查是不是太重"唯一可靠的依据就是历史耗时。
 * 见 docs/adr/0003。
 */
public class SqlExecutor implements QueryExecutor {

    private static final Logger log = LoggerFactory.getLogger(SqlExecutor.class);

    /** 默认单次查询超时。见类注释。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 120;

    /**
     * 默认行数上限。
     *
     * <p>数据质量的指标是单值，理论上 1 行就够。设 1000 是为了让
     * "指标表达式写成了非聚合查询"这种情况**能跑出结果而不是抛异常**——
     * 然后由调用方（{@code MetricExpressionValidator} 的单值校验）明确拒绝，
     * 报出"表达式必须返回单值"这种用户能看懂的话。
     *
     * <p>如果这里就抛 {@code setMaxRows} 截断，用户看到的会是"结果被截断"，
     * 而真实原因是他的表达式写错了。
     */
    public static final int DEFAULT_MAX_ROWS = 1000;

    private final DatasourceResolver registry;
    private final int maxRows;
    private final int timeoutSeconds;

    public SqlExecutor(DatasourceResolver registry) {
        this(registry, DEFAULT_MAX_ROWS, DEFAULT_TIMEOUT_SECONDS);
    }

    public SqlExecutor(DatasourceResolver registry, int maxRows, int timeoutSeconds) {
        this.registry = registry;
        this.maxRows = maxRows;
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * 一次执行的结局：**数据或异常，但都带执行元数据**。
     *
     * @param result     结果；失败时为 {@code null}
     * @param durationMs 耗时。判断"这条检查是不是太重"的唯一依据
     * @param truncated  是否因行数上限被截断。截断必须显式，不能静默
     */
    public record Execution(QueryResult result, long durationMs, boolean truncated) {
    }

    /**
     * 执行并取回结果。
     *
     * @throws SqlExecutionException 连接不可用、SQL 被拒、或执行失败
     */
    public Execution execute(String datasourceId, RenderedSql sql) {
        String rejection = rejectUnsafe(sql.sql());
        if (rejection != null) {
            // 渲染器本该只产出 SELECT。走到这里说明它有 bug——记 error 而不是 warn
            log.error("拒绝执行非只读 SQL（渲染器缺陷）：{}", sql.sql());
            throw new SqlExecutionException(rejection);
        }

        long t0 = System.currentTimeMillis();
        try (Connection c = registry.resolve(datasourceId).getConnection();
             PreparedStatement ps = c.prepareStatement(sql.sql())) {

            ps.setMaxRows(maxRows);
            ps.setQueryTimeout(timeoutSeconds);
            for (int i = 0; i < sql.params().size(); i++) {
                ps.setObject(i + 1, sql.params().get(i));
            }

            try (ResultSet rs = ps.executeQuery()) {
                QueryResult result = read(rs);
                long duration = System.currentTimeMillis() - t0;
                boolean truncated = result.rowCount() >= maxRows;
                if (truncated) {
                    log.warn("查询结果达到行数上限 {}，可能被截断：{}", maxRows, sql.sql());
                }
                log.debug("查询完成：{} 行，耗时 {}ms", result.rowCount(), duration);
                return new Execution(result, duration, truncated);
            }
        } catch (DatasourceResolver.DatasourceUnavailableException e) {
            throw new SqlExecutionException(e.getMessage(), e);
        } catch (Exception e) {
            // 把数据库的报错原样带出来——排查时它是第一现场。
            // 但它可能含表名/列名，上层要决定是否给最终用户看
            throw new SqlExecutionException("查询执行失败：" + e.getMessage(), e);
        }
    }

    /**
     * 执行并取单值。
     *
     * <p>这是数据质量最常用的入口：每个指标都返回一个数。
     * 内部不吞异常——失败必须是失败，不能变成 0。
     *
     * @return 单值；SQL NULL 时返回 {@code null}（**不是 0**）
     */
    public ScalarResult executeScalar(String datasourceId, RenderedSql sql) {
        Execution exec = execute(datasourceId, sql);
        QueryResult r = exec.result();
        if (r.isEmpty()) {
            return new ScalarResult(null, true, exec.durationMs(), 0);
        }
        if (r.rowCount() > 1) {
            // 指标表达式本该返回单值。多行说明表达式写错了（漏了聚合），
            // 这种错必须报出来，不能悄悄取第一行——那会给出一个看起来正常的错数
            throw new SqlExecutionException(
                    "指标查询返回了 " + r.rowCount() + " 行，指标表达式必须返回单值"
                            + "（是不是漏了聚合函数？）");
        }
        boolean isNull = r.scalarIsNull();
        Double value = isNull ? null : r.scalar();
        return new ScalarResult(value, isNull, exec.durationMs(), r.rowCount());
    }

    /**
     * 单值结果。
     *
     * @param value      值；{@code isNull} 为 true 时是 {@code null}
     * @param isNull     SQL 结果是 NULL。**它与"值是 0"是两件事**——
     *                   判 0 会得出"数据正常"的假结论
     * @param durationMs 耗时
     * @param rowCount   返回行数
     */
    public record ScalarResult(Double value, boolean isNull, long durationMs, int rowCount) {
    }

    private static QueryResult read(ResultSet rs) throws Exception {
        ResultSetMetaData md = rs.getMetaData();
        int cols = md.getColumnCount();

        List<String> columns = new ArrayList<>(cols);
        for (int i = 1; i <= cols; i++) {
            columns.add(md.getColumnLabel(i));
        }

        List<List<Object>> rows = new ArrayList<>();
        while (rs.next()) {
            List<Object> row = new ArrayList<>(cols);
            for (int i = 1; i <= cols; i++) {
                row.add(rs.getObject(i));
            }
            rows.add(row);
        }
        return new QueryResult(columns, rows);
    }

    /**
     * 只读校验。
     *
     * <p>与 {@code MetricExpressionValidator} 同源但**不共用同一份实现**：
     * 那个面向"人写的 SQL 片段"，这个面向"我们渲染的 SQL"。
     * 两者是**不同的信任来源**，各自都要有闸门——
     * 共用一个实现会让"校验器被改松"同时削弱两道防线。
     *
     * @return null 表示通过
     */
    static String rejectUnsafe(String sql) {
        if (sql == null || sql.isBlank()) {
            return "拒绝执行：SQL 为空";
        }
        String normalized = sql.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("select") && !normalized.startsWith("with")) {
            return "拒绝执行：只允许 SELECT / WITH 开头的只读查询";
        }
        if (normalized.replaceAll(";\\s*$", "").contains(";")) {
            return "拒绝执行：不允许多语句";
        }
        return null;
    }

    /** 执行失败。消息里可能含数据库的原始报错，上层决定是否透出给用户。 */
    public static class SqlExecutionException extends RuntimeException {
        public SqlExecutionException(String message) {
            super(message);
        }

        public SqlExecutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
