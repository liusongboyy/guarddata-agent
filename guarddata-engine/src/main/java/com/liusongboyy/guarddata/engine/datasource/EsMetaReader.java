package com.liusongboyy.guarddata.engine.datasource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 用 ES 的 SQL 接口读元数据。
 *
 * <h2>为什么不能复用 {@link MetaReader}</h2>
 *
 * <p>{@code MetaReader} 依赖 {@code DatabaseMetaData.getTables/getColumns/
 * getPrimaryKeys}——那是 JDBC 标准。ES 的 SQL 插件**不提供**完整的
 * JDBC 元数据（即使有驱动，那些方法大多抛 {@code SQLFeatureNotSupportedException}）。
 *
 * <p>但 ES 的 SQL 有自己的两条命令：
 *
 * <pre>
 * SHOW TABLES               → column | type | kind
 * DESCRIBE "orders"         → column | type | mapping
 * </pre>
 *
 * <p>两条都返回标准的 {@code columns}/{@code rows} 结构，与普通查询一样解析。
 *
 * <h2>三条与关系库不同的语义</h2>
 *
 * <ol>
 *   <li><b>没有 schema</b> —— ES 的 index 是全局的。{@code listTables} 忽略 schema 参数</li>
 *   <li><b>没有主键</b> —— ES 没有主键概念（{@code _id} 是文档标识，不是业务主键）。
 *       空列表是正确结果，不是"读失败"</li>
 *   <li><b>没有分区</b> —— 返回空列表。时间条件靠 {@code date} 字段的范围查询，
 *       不靠分区裁剪</li>
 * </ol>
 *
 * <h2>列名里的 {@code .keyword}</h2>
 *
 * <p>ES 的 text 字段会派生一个 {@code .keyword} 子字段（用于精确匹配与聚合）。
 * {@code DESCRIBE} 会把它作为独立的一行返回。**必须过滤掉**：
 * 它不是一个真实的数据列，把它当列会让"空值率检查"之类的配置指向
 * 一个不存在于业务语义里的字段。
 */
public class EsMetaReader {

    private static final Logger log = LoggerFactory.getLogger(EsMetaReader.class);

    /** ES 系统 index 前缀。这些不该出现在"可接入"列表里。 */
    private static final List<String> SYSTEM_PREFIXES = List.of(
            ".kibana", ".security", ".monitoring", ".watcher", ".tasks",
            ".geoip_databases", ".apm-agent-configuration");

    private final QueryExecutor executor;
    private final com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect dialect;

    public EsMetaReader(QueryExecutor executor,
                        com.liusongboyy.guarddata.engine.datasource.dialect.SqlDialect dialect) {
        this.executor = executor;
        this.dialect = dialect;
    }

    /**
     * 列出 index。
     *
     * @param datasourceId 数据源
     * @return index 列表。{@code comment} 恒为空（ES 没有表注释）
     */
    public List<MetaReader.TableMeta> listTables(String datasourceId) {
        QueryResult r = run(datasourceId, "SHOW TABLES");
        // 列通常是 column / type / kind —— 第一列就是表名
        List<MetaReader.TableMeta> out = new ArrayList<>(r.rowCount());
        for (List<Object> row : r.rows()) {
            if (row.isEmpty() || row.get(0) == null) {
                continue;
            }
            String name = String.valueOf(row.get(0));
            if (isSystemIndex(name)) {
                continue;
            }
            // kind 列（第 3 列）区分 TABLE / VIEW / ALIAS，
            // 对应我们的 TableMeta.type
            String kind = row.size() > 2 && row.get(2) != null
                    ? String.valueOf(row.get(2)) : "TABLE";
            out.add(new MetaReader.TableMeta(name, "", kind, null));
        }
        log.debug("ES 数据源 {} 读到 {} 个 index", datasourceId, out.size());
        return out;
    }

    /**
     * 列出字段。
     *
     * @param datasourceId 数据源
     * @param table        index 名
     * @return 字段列表。{@code primary} 恒为 false、{@code comment} 恒为空
     */
    public List<MetaReader.ColumnMeta> listColumns(String datasourceId, String table) {
        if (table == null || table.isBlank()) {
            throw new IllegalArgumentException("index 名不能为空");
        }
        // DESCRIBE 的表名要加引号：index 名里可能有 - 或 .（如 nginx-access-2026.11）
        QueryResult r = run(datasourceId,
                "DESCRIBE " + dialect.quoteIdentifier(table));

        List<MetaReader.ColumnMeta> out = new ArrayList<>(r.rowCount());
        for (List<Object> row : r.rows()) {
            if (row.isEmpty() || row.get(0) == null) {
                continue;
            }
            String name = String.valueOf(row.get(0));
            if (name.endsWith(".keyword") || name.endsWith(".text")) {
                // 派生字段，不是真实列。见类注释
                continue;
            }
            String type = row.size() > 1 && row.get(1) != null
                    ? String.valueOf(row.get(1)) : "";
            // ES 的映射：所有字段在 SQL 层都"可空"（文档里没有字段就是 null）。
            // 报 false 会让"空值率检查"被排除，而那恰恰是 ES 上最需要的一类检查
            out.add(new MetaReader.ColumnMeta(name, type, true, false, ""));
        }
        return out;
    }

    /** 跑一条元数据查询。**失败要抛，不能返回空** —— 与 MetaReader 同一判据。 */
    private QueryResult run(String datasourceId, String sql) {
        try {
            return executor.executeMetadata(datasourceId, sql).result();
        } catch (RuntimeException e) {
            throw new SqlExecutor.SqlExecutionException(
                    "读取 ES 元数据失败（%s）：%s".formatted(sql, e.getMessage()), e);
        }
    }

    static boolean isSystemIndex(String name) {
        if (name == null) {
            return true;
        }
        String n = name.toLowerCase(Locale.ROOT);
        return SYSTEM_PREFIXES.stream().anyMatch(n::startsWith);
    }
}
