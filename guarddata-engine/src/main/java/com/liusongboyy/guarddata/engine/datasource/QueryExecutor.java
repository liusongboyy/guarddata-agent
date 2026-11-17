package com.liusongboyy.guarddata.engine.datasource;

/**
 * 执行一条只读查询。**engine 里唯一的执行入口。**
 *
 * <h2>为什么要有这一层</h2>
 *
 * <p>本产品的目标数据源不全是关系型。Elasticsearch 用 SQL 插件提供了一个
 * SQL 方言的**HTTP 接口**（{@code POST /_xpack/sql}），但它没有可用的 JDBC 驱动
 * （6.8.6 的驱动在 Maven Central 上拿不到）。
 *
 * <p>在引入 ES 之前，{@code SqlExecutor} 直接绑 JDBC（{@code Connection} /
 * {@code PreparedStatement} / {@code ResultSet}）。要做到"同一个检查逻辑
 * 对 MySQL 与 ES 都成立"，唯一可行的切法是：**把"执行"抽象出去，
 * 判定与渲染保持不变**。
 *
 * <h2>契约：只读、有超时、有行数上限</h2>
 *
 * <p>不管实现是 JDBC 还是 HTTP，三条都必须守住：
 *
 * <ul>
 *   <li><b>只读</b> —— 拒绝非 SELECT 语句。这是纵深防御的第二道
 *       （第一道是渲染器只产出 SELECT）</li>
 *   <li><b>超时</b> —— 慢查询会占住连接/线程，必须能中断</li>
 *   <li><b>行数上限</b> —— 大结果集会打爆内存</li>
 * </ul>
 *
 * <p>实现方**不得**在失败时返回空结果：失败就是失败。把"查不到"
 * 伪装成"查到了 0 条"会让基线里混进假数据。
 */
public interface QueryExecutor {

    /**
     * 执行。
     *
     * @param datasourceId 数据源 id
     * @param sql          已渲染的 SQL
     * @throws SqlExecutor.SqlExecutionException 连接不可用、SQL 被拒、或执行失败
     */
    SqlExecutor.Execution execute(String datasourceId, RenderedSql sql);

    /**
     * 执行元数据查询（{@code SHOW TABLES} / {@code DESCRIBE}）。
     *
     * <h2>为什么单独一个方法</h2>
     *
     * <p>{@link #execute} 只接受 {@code SELECT} / {@code WITH} 开头的语句——
     * 那是给业务查询的纵深防御。而元数据查询的合法前缀是
     * {@code SHOW} / {@code DESCRIBE}，它们同样是只读的，但过不了那道检查。
     *
     * <p>**这个入口的语句只能由本模块的元数据读取器构造**，不接受用户输入。
     * 实现方仍需拒绝非 SHOW/DESCRIBE 的语句。
     *
     * <p>默认实现抛"不支持"：JDBC 的元数据走 {@code DatabaseMetaData}，
     * 不需要这个方法。只有 ES 需要。
     */
    default SqlExecutor.Execution executeMetadata(String datasourceId, String statement) {
        throw new SqlExecutor.SqlExecutionException(
                "该数据源类型不支持元数据查询语句：" + statement);
    }
}
