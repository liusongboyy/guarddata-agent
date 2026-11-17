package com.liusongboyy.guarddata.engine.datasource;

/**
 * 按数据源类型分派到 JDBC 或 ES HTTP。
 *
 * <h2>为什么需要它，而不是让调用方自己判断</h2>
 *
 * <p>判断"这个数据源该走哪条执行路径"需要知道 {@code db_type}，
 * 而那是配置层的知识。让每个调用点（检查执行、归因、接入向导的画像）
 * 各判一次，就会有地方漏判——漏判的症状是"某个功能在 ES 上莫名失败"。
 *
 * <p>所以分派集中在这一处：调用方只写 {@code executor.execute(dsId, sql)}，
 * 与数据源是 MySQL 还是 ES 无关。
 */
public class RoutingExecutor implements QueryExecutor {

    private final QueryExecutor jdbc;
    private final QueryExecutor elasticsearch;
    private final DbTypeSource dbTypes;

    /**
     * @param jdbc          JDBC 执行器（MySQL / PG / Doris / StarRocks）
     * @param elasticsearch ES 执行器；为 null 时 ES 数据源会明确报错
     * @param dbTypes       查某个数据源的 db_type
     */
    public RoutingExecutor(QueryExecutor jdbc, QueryExecutor elasticsearch,
                           DbTypeSource dbTypes) {
        this.jdbc = jdbc;
        this.elasticsearch = elasticsearch;
        this.dbTypes = dbTypes;
    }

    @Override
    public SqlExecutor.Execution execute(String datasourceId, RenderedSql sql) {
        String dbType = dbTypes.dbTypeOf(datasourceId);
        if (isElasticsearch(dbType)) {
            if (elasticsearch == null) {
                // 明确说"没配"而不是让它落到 JDBC 分支报一个莫名其妙的驱动错误
                throw new SqlExecutor.SqlExecutionException(
                        "数据源 %s 是 Elasticsearch，但 ES 执行器未启用".formatted(datasourceId));
            }
            return elasticsearch.execute(datasourceId, sql);
        }
        return jdbc.execute(datasourceId, sql);
    }

    /**
     * 元数据查询也走分派。
     *
     * <p>**不实现这个方法会让 ES 的元数据读取全部失败**——
     * 接口的默认实现是"抛不支持"，而 {@code EsMetaReader} 拿到的
     * 是路由执行器（不是 EsSqlExecutor），于是 {@code SHOW TABLES}
     * 会报"该数据源类型不支持元数据查询"。
     *
     * <p>症状是"接入向导里 ES 的索引列表是空的"或 500，
     * 而真实原因是分派器漏转发了一层。
     */
    @Override
    public SqlExecutor.Execution executeMetadata(String datasourceId, String statement) {
        String dbType = dbTypes.dbTypeOf(datasourceId);
        if (isElasticsearch(dbType)) {
            if (elasticsearch == null) {
                throw new SqlExecutor.SqlExecutionException(
                        "数据源 %s 是 Elasticsearch，但 ES 执行器未启用".formatted(datasourceId));
            }
            return elasticsearch.executeMetadata(datasourceId, statement);
        }
        return jdbc.executeMetadata(datasourceId, statement);
    }

    /** ES 的类型标识（大小写不敏感）。 */
    static boolean isElasticsearch(String dbType) {
        if (dbType == null) {
            return false;
        }
        String t = dbType.trim().toUpperCase(java.util.Locale.ROOT);
        return t.equals("ELASTICSEARCH") || t.equals("ES");
    }

    /** 查数据源类型。由 service 层实现。 */
    public interface DbTypeSource {
        /**
         * @return db_type，如 {@code MYSQL5.7} / {@code ELASTICSEARCH}；
         *         数据源不存在时返回 null（由执行器报错）
         */
        String dbTypeOf(String datasourceId);
    }
}
