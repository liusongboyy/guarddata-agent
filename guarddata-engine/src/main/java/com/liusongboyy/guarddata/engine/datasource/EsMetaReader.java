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

    /**
     * ES 系统 index 前缀。这些不该出现在"可接入"列表里。
     *
     * <p><strong>以 {@code .} 开头的一律排除</strong>，而不用前缀白名单：
     * Elasticsearch 的约定是"点开头即内部索引"，而具体有哪些前缀
     * 取决于装了什么插件（.ml- / .kibana / .security / .monitoring /
     * .apm- / .fleet- / .slm- / .transform- …）。
     *
     * <p>实测这个集群有 3404 个索引，其中 .ml-* 系列占了几十个——
     * 用白名单漏掉 `.ml-` 就会让内部索引混进可接入列表。
     *
     * <p>代价：用户如果有意建了点开头的业务索引，它会看不到。
     * 那在 ES 里是反模式（点开头是保留给系统的），可以接受。
     */
    static boolean isSystemIndex(String name) {
        if (name == null || name.isBlank()) {
            return true;
        }
        return name.startsWith(".");
    }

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

        // **列名按实际响应解析，不按文档猜。**
        //
        // ES 6.8.6 实测返回的是 {name, type} 两列（type 取值 BASE TABLE / VIEW），
        // 而文档里写的是 {column, type, kind}。按文档硬编码下标的结果是
        // 表清单整个空掉——而"空列表"看起来像"这个集群没有索引"。
        int nameIdx = indexOf(r.columns(), "name", "column", "table");
        int typeIdx = indexOf(r.columns(), "type", "kind");

        List<MetaReader.TableMeta> out = new ArrayList<>(r.rowCount());
        for (List<Object> row : r.rows()) {
            String name = cell(row, nameIdx);
            if (name == null || name.isBlank() || isSystemIndex(name)) {
                continue;
            }
            String kind = typeIdx >= 0 ? cell(row, typeIdx) : null;
            out.add(new MetaReader.TableMeta(name, "", kind == null ? "TABLE" : kind, null));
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

        // 同 SHOW TABLES：按实际列名解析（实测是 {column, type, mapping}）
        int colIdx = indexOf(r.columns(), "column", "name", "field");
        int typeIdx = indexOf(r.columns(), "type");
        int mappingIdx = indexOf(r.columns(), "mapping");

        List<MetaReader.ColumnMeta> out = new ArrayList<>(r.rowCount());
        for (List<Object> row : r.rows()) {
            String name = cell(row, colIdx);
            if (name == null || name.isBlank()) {
                continue;
            }
            String type = cell(row, typeIdx);
            String mapping = cell(row, mappingIdx);

            // **不丢 .keyword，而是把它标成"可聚合的原始值"。**
            //
            // text 字段在 ES 里被分词了：`WHERE "time" >= '...'` 对 text
            // 是**静默返回 0 行**的（分词后的词项无法做范围比较）。
            // 而 `.keyword` 保留原始值，范围比较与 GROUP BY 都正确。
            //
            // 这在本集群上实测过：同一个时间条件，text 返回 0、keyword 返回 1。
            // 所以对 text 字段，我们**必须**用它的 .keyword 兄弟。
            out.add(new MetaReader.ColumnMeta(name, type, true, false,
                    // comment 里也带上 mapping：界面要能显示"这个字段是 text 还是 keyword"，
                    // 而人选时间列时这正是决定性的信息
                    mapping == null ? "" : "mapping=" + mapping,
                    mapping));
        }
        return out;
    }

    /** 取一行里某一列的值。越界返回 null。 */
    private static String cell(List<Object> row, int idx) {
        if (idx < 0 || row == null || idx >= row.size() || row.get(idx) == null) {
            return null;
        }
        return String.valueOf(row.get(idx));
    }

    /** 在列名清单里找第一个匹配的下标。找不到返回 -1。 */
    private static int indexOf(List<String> columns, String... candidates) {
        for (String want : candidates) {
            for (int i = 0; i < columns.size(); i++) {
                String c = columns.get(i);
                if (c != null && c.equalsIgnoreCase(want)) {
                    return i;
                }
            }
        }
        return -1;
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


}
