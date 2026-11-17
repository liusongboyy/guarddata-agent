package com.liusongboyy.guarddata.engine.datasource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从数据源读取表与列的元数据。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>接入一张表时，表名与列名全靠管理员手打的话，一个拼写错误会在
 * **第一次检查执行时**才暴露，报 {@code Unknown column}，
 * 用户看不懂，管理员得翻日志。有了它，名字是**选**出来的而不是**敲**出来的。
 *
 * <p>另外两件事也依赖它：
 * <ul>
 *   <li>表画像（基数、空值率、样例）→ 建议检查与维度候选</li>
 *   <li>结构变更检测 → 每次检查前比对列清单，成本近 0</li>
 * </ul>
 *
 * <h2>catalog 与 schema 的差异</h2>
 *
 * <p>各家的语义不同：MySQL 把「库」放在 catalog 里（schema 为 null），
 * PostgreSQL 用 schema（catalog 为 null）。故这里先按 catalog 查，
 * 查不到再按 schema 查——两种主流写法都覆盖到，不必为每种库写一套。
 * **两者都查不到就是真的没有表**，不是"还没支持"。
 */
public class MetaReader {

    private static final Logger log = LoggerFactory.getLogger(MetaReader.class);

    /** 只看这两类。系统表、临时表不进监控。 */
    private static final String[] TABLE_TYPES = {"TABLE", "VIEW"};

    private final DatasourceResolver resolver;

    public MetaReader(DatasourceResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * 一张表。
     *
     * @param name    表名
     * @param comment 表注释。各库支持程度不一，取不到时为空串
     * @param type    TABLE / VIEW
     * @param schema  所属库。**多库实例里这是必需信息**——
     *                两个库都有 {@code orders} 时只报表名会让用户选错表，
     *                而错的表现是"数字不对"
     */
    public record TableMeta(String name, String comment, String type, String schema) {
    }

    /**
     * 一列。
     *
     * @param name     列名。**这是渲染器会原样引用的名字**，必须是库里的原文
     * @param type     数据库类型名，如 {@code varchar(50)}
     * @param nullable 是否可空。**空值率检查只对可空列有意义**
     * @param primary  是否主键。**维度候选要排除主键**
     * @param comment  列注释
     * @param mapping  底层映射类型。**只有 ES 有值**（如 {@code text} / {@code keyword} /
     *                 {@code long} / {@code date}）；关系库为 null。
     *                 渲染器要靠它决定"这一列能不能直接比较"——
     *                 ES 的 text 字段被分词，范围比较会静默返回 0 行
     */
    public record ColumnMeta(String name, String type, boolean nullable,
                             boolean primary, String comment, String mapping) {

        /** 关系库用：没有 mapping 概念。 */
        public ColumnMeta(String name, String type, boolean nullable,
                          boolean primary, String comment) {
            this(name, type, nullable, primary, comment, null);
        }
    }

    /**
     * 一个分区。
     *
     * @param name      分区名（MySQL 的 {@code PARTITION_NAME}），非分区表为 null
     * @param value     分区描述（{@code PARTITION_DESCRIPTION}，如 {@code 738000}）。
     *                  MySQL 的 RANGE 分区里它是一个值而不是日期，调用方要自己解释
     * @param rowCount  该分区的近似行数（{@code TABLE_ROWS}）。**是估算值**，
     *                  InnoDB 的这个数字可能相差数倍，只能用来排序，不能用来判定
     */
    public record PartitionMeta(String name, String value, long rowCount) {
    }

    /**
     * 列出数据源里的表。
     */
    public List<TableMeta> listTables(String datasourceId) {
        try (Connection c = resolver.resolve(datasourceId).getConnection()) {
            DatabaseMetaData md = c.getMetaData();

            List<TableMeta> tables = readTables(md, c.getCatalog(), null);
            if (tables.isEmpty()) {
                // MySQL 走 catalog，PostgreSQL 走 schema——见类注释
                tables = readTables(md, null, c.getSchema());
            }

            // **连接没指定默认库时**（URL 不带库名），MySQL 体系的 getTables 常把
            // 所有库的表一起返回，且 TABLE_SCHEM 为空。补一次按 schema 读，
            // 这次才能拿到每张表真正属于哪个库
            if (tables.stream().anyMatch(t -> isBlank(t.schema()))) {
                List<TableMeta> bySchema = readTables(md, null, null);
                if (!bySchema.isEmpty()) {
                    tables = bySchema;
                }
            }

            // 注释为空时用 information_schema 补——Doris/StarRocks 的 JDBC
            // REMARKS 常为空，而表注释是挑表时最主要的线索
            boolean anyBlank = tables.stream().anyMatch(t -> isBlank(t.comment()));
            if (anyBlank) {
                Map<String, TableExtras> extras = readTableExtras(c, c.getCatalog(), c.getSchema());
                List<TableMeta> enriched = new ArrayList<>(tables.size());
                for (TableMeta t : tables) {
                    TableExtras e = extras.get(t.name().toLowerCase(Locale.ROOT));
                    String comment = !isBlank(t.comment()) ? t.comment() : (e == null ? "" : e.comment());
                    // 库名优先用 JDBC 给的；Doris 的 JDBC 不给（全是 null），
                    // 从 information_schema 反查出来补上
                    String schema = !isBlank(t.schema()) ? t.schema() : (e == null ? null : e.schema());
                    enriched.add(new TableMeta(t.name(), comment, t.type(), blankToNull(schema)));
                }
                tables = enriched;
            }

            // 过滤系统库。Doris/StarRocks 的 getTables 会把 __internal_schema、
            // information_schema、mysql 一起返回，这些表对监控毫无意义，
            // 却会占掉列表的一半以上（实测 525 张里有 60 多张是内部表）
            tables = tables.stream().filter(t -> !isSystemSchema(t.schema())).toList();

            log.debug("数据源 {} 读到 {} 张表", datasourceId, tables.size());
            return tables;
        } catch (Exception e) {
            throw new DatasourceResolver.DatasourceUnavailableException(
                    "读取表清单失败：" + e.getMessage(), e);
        }
    }

    private static List<TableMeta> readTables(DatabaseMetaData md, String catalog, String schema)
            throws Exception {
        List<TableMeta> out = new ArrayList<>();
        try (ResultSet rs = md.getTables(catalog, schema, "%", TABLE_TYPES)) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (isBlank(name)) {
                    continue;
                }
                out.add(new TableMeta(name, nullToEmpty(rs.getString("REMARKS")),
                        nullToEmpty(rs.getString("TABLE_TYPE")),
                        nullToEmpty(rs.getString("TABLE_SCHEM"))));
            }
        }
        return out;
    }

    /**
     * 列出某张表的列（指定库）。
     *
     * @param schema 所属库。**多库实例必须传**——只按表名查会拿到其中一个库的列，
     *               而选错列的表现是"数字不对"，不报错
     */
    public List<ColumnMeta> listColumns(String datasourceId, String schema, String table) {
        if (isBlank(table)) {
            throw new IllegalArgumentException("表名不能为空");
        }
        try (Connection c = resolver.resolve(datasourceId).getConnection()) {
            DatabaseMetaData md = c.getMetaData();

            String useSchema = isBlank(schema) ? c.getSchema() : schema;
            List<ColumnMeta> columns = isBlank(useSchema)
                    ? readColumns(md, c.getCatalog(), null, table)
                    : readColumns(md, null, useSchema, table);
            if (columns.isEmpty()) {
                columns = readColumns(md, c.getCatalog(), null, table);
            }
            if (columns.isEmpty()) {
                columns = readColumns(md, null, c.getSchema(), table);
            }
            return columns;
        } catch (Exception e) {
            throw new DatasourceResolver.DatasourceUnavailableException(
                    "读取字段清单失败：" + e.getMessage(), e);
        }
    }

    private static List<ColumnMeta> readColumns(DatabaseMetaData md, String catalog,
                                                String schema, String table) throws Exception {
        // 主键要单独查——getColumns 的结果里没有这个信息。
        // 用 IS_AUTOINCREMENT 冒充主键是错的：自增列通常是主键，
        // 但主键不一定是自增（复合主键、业务主键都不自增）
        Set<String> primaryKeys = new HashSet<>();
        try (ResultSet pk = md.getPrimaryKeys(catalog, schema, table)) {
            while (pk.next()) {
                String name = pk.getString("COLUMN_NAME");
                if (name != null) {
                    primaryKeys.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }

        List<ColumnMeta> out = new ArrayList<>();
        try (ResultSet rs = md.getColumns(catalog, schema, table, "%")) {
            while (rs.next()) {
                String name = rs.getString("COLUMN_NAME");
                if (isBlank(name)) {
                    continue;
                }
                String type = nullToEmpty(rs.getString("TYPE_NAME"));
                int size = rs.getInt("COLUMN_SIZE");
                // 把长度带上：varchar(50) 与 varchar(4000) 在"能不能做维度"上的
                // 判断完全不同，只给 TYPE_NAME 会丢掉这个信息
                if (size > 0 && needsSize(type)) {
                    type = type + "(" + size + ")";
                }
                boolean nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                out.add(new ColumnMeta(name, type, nullable,
                        primaryKeys.contains(name.toLowerCase(Locale.ROOT)),
                        nullToEmpty(rs.getString("REMARKS"))));
            }
        }
        return out;
    }

    private static boolean needsSize(String type) {
        String t = type.toUpperCase(Locale.ROOT);
        return t.contains("CHAR") || t.contains("DECIMAL") || t.contains("NUMERIC");
    }

    /**
     * 列出某张表的分区。
     *
     * <h2>为什么 M0 就需要它</h2>
     *
     * <p>ADR-0003 把「时间列与分区方式」定为接入必填项，理由是它把检查成本
     * 从 O(表总量) 降到 O(单分区)。而"分区方式"要落地，就得能真的读到分区列表——
     * 否则用户在接入时填的分区表达式永远没法验证对不对。
     *
     * <h2>只用 information_schema，不走 JDBC</h2>
     *
     * <p>{@code DatabaseMetaData} 没有分区相关的标准方法。MySQL 体系
     * （含 Doris/StarRocks）的 {@code information_schema.partitions} 是唯一通用来源。
     * PostgreSQL 走声明式分区，表名在 {@code pg_class}/{@code pg_inherits} 里——
     * 那是另一套查询，首版不实现，**返回空列表而不是报错**：
     * 非分区表本来就该返回空，而"这个库不支持读分区"与"这张表没分区"
     * 在调用方看来是同一件事（都不做分区裁剪）。
     *
     * @return 分区列表；非分区表或库不支持时为空列表
     */
    public List<PartitionMeta> listPartitions(String datasourceId, String schema, String table) {
        if (isBlank(table)) {
            throw new IllegalArgumentException("表名不能为空");
        }
        String sql = """
                SELECT partition_name, partition_description, table_rows
                FROM information_schema.partitions
                WHERE table_name = ?
                  AND partition_name IS NOT NULL
                """;
        try (Connection c = resolver.resolve(datasourceId).getConnection()) {
            String db = isBlank(schema) ? c.getCatalog() : schema;
            String effective = isBlank(db)
                    ? sql
                    : sql + " AND table_schema = ?";
            try (PreparedStatement ps = c.prepareStatement(effective)) {
                ps.setString(1, table);
                if (!isBlank(db)) {
                    ps.setString(2, db);
                }
                List<PartitionMeta> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new PartitionMeta(
                                rs.getString("partition_name"),
                                rs.getString("partition_description"),
                                rs.getLong("table_rows")));
                    }
                }
                // 按分区描述排序：RANGE 分区里它是递增的值，字符串序在这里恰好可用。
                // **不按 name 排**——p1/p2/p10 的字符串序是 p1, p10, p2
                out.sort((a, b) -> String.valueOf(a.value()).compareTo(String.valueOf(b.value())));
                return out;
            }
        } catch (Exception e) {
            // 非分区表、或这个库没有 information_schema.partitions（PostgreSQL）
            log.debug("读取分区失败（按未分区处理）：datasource={} table={} 原因={}",
                    datasourceId, table, e.getMessage());
            return List.of();
        }
    }

    /**
     * 用 {@code information_schema} 补表注释。
     *
     * <p>JDBC 的 REMARKS 在不少驱动上是空的，**Doris / StarRocks 尤其如此**——
     * 它们把注释存在 {@code information_schema.tables} 里，JDBC 层不返回。
     * 而表注释在挑表时是主要线索：500 张表里靠名字猜用途，比看起来慢得多。
     *
     * <p>失败不能影响主流程：这条查询依赖 information_schema 的列名（各家有差异），
     * 查不到就返回空 map 让调用方保持原样——补注释是增强，不是前置条件。
     */
    private static Map<String, TableExtras> readTableExtras(Connection c, String catalog, String schema) {
        Map<String, TableExtras> out = new HashMap<>();
        // 没有默认库时查全部：Doris 的 information_schema 里每行自带 table_schema，
        // 取到它就是表所属的库
        String db = !isBlank(schema) ? schema : catalog;
        String sql = !isBlank(db)
                ? "SELECT table_schema, table_name, table_comment, table_rows "
                        + "FROM information_schema.tables WHERE table_schema = ?"
                : "SELECT table_schema, table_name, table_comment, table_rows "
                        + "FROM information_schema.tables";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (!isBlank(db)) {
                ps.setString(1, db);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("table_name");
                    if (name == null) {
                        continue;
                    }
                    // **键只用表名。** Doris/StarRocks 的 JDBC getTables 连
                    // TABLE_SCHEM 都不返回（实测全是 null），按"库\0表"拼键
                    // 永远匹配不上——注释就一直是空的
                    out.put(name.toLowerCase(Locale.ROOT),
                            new TableExtras(nullToEmpty(rs.getString("table_comment")),
                                    rs.getLong("table_rows"), nullToEmpty(rs.getString("table_schema"))));
                }
            }
        } catch (Exception e) {
            log.debug("读取 information_schema 全量失败，退化为最小列集：{}", e.getMessage());
            return readTableExtrasMinimal(c);
        }
        return out;
    }

    /**
     * 最小列集兜底。
     *
     * <p>Doris / StarRocks / TiDB 的 {@code information_schema} 在列名上有差异
     * （有无 {@code table_rows}）。带它的查询失败时不能就此放弃注释——
     * <b>注释是挑表时最需要的那个信息</b>。
     */
    private static Map<String, TableExtras> readTableExtrasMinimal(Connection c) {
        Map<String, TableExtras> out = new LinkedHashMap<>();
        String sql = "SELECT table_schema, table_name, table_comment FROM information_schema.tables";
        try (java.sql.Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String name = rs.getString("table_name");
                if (name == null) {
                    continue;
                }
                out.put(name.toLowerCase(Locale.ROOT),
                        new TableExtras(nullToEmpty(rs.getString("table_comment")), -1,
                                nullToEmpty(rs.getString("table_schema"))));
            }
        } catch (Exception e) {
            log.debug("最小列集也取不到表注释：{}", e.getMessage());
        }
        return out;
    }

    /**
     * 系统库。这些库里的表不该出现在挑表列表里。
     *
     * <p>用精确匹配而不是 startsWith：用户自己的库可能叫 {@code mysql_analysis}，
     * 那是有意义的。
     */
    private static boolean isSystemSchema(String schema) {
        if (isBlank(schema)) {
            return false;
        }
        return switch (schema.toLowerCase(Locale.ROOT)) {
            case "__internal_schema", "information_schema", "mysql",
                 "performance_schema", "sys", "pg_catalog", "pg_toast" -> true;
            default -> false;
        };
    }

    /** {@code information_schema} 里的补充信息。 */
    private record TableExtras(String comment, long rowCount, String schema) {
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }

    private static String nullToEmpty(String v) {
        return v == null ? "" : v;
    }

    private static String blankToNull(String v) {
        return isBlank(v) ? null : v;
    }
}
