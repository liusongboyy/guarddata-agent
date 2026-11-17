package com.liusongboyy.guarddata.engine.datasource.dialect;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 按 {@code db_type} 取方言。
 *
 * <p><strong>未知类型抛异常，不回落默认方言。</strong>回落是最省事也最危险的写法：
 * 拿 MySQL 方言去渲染 StarRocks 查询，语法可能碰巧对，但分区裁剪、近似去重的
 * 能力探测会全部落空——而表现是"检查跑得慢"或"指标值略有偏差"，
 * 离真实原因（方言选错）很远。宁可在这里明确失败。
 *
 * <h2>本工程首版只注册四种</h2>
 *
 * <p>MySQL / Doris / StarRocks / PostgreSQL。与 docs/requirements.md F1.2 一致。
 * Oracle 与 SQL Server 是 P1，Hive/Trino 是 P2——**不预埋**。
 *
 * <p>不预埋的理由：每种方言都要有对应的连接测试、分区裁剪实现与真库测试。
 * 注册一个没人验证过的方言，等于给用户一个"看起来支持"的选项，
 * 而它出错时不会报"不支持"，只会给出错的结果。
 */
public final class SqlDialects {

    /** 注册表。key 统一小写，查表时也小写化，避免大小写差异导致查不到。 */
    private static final Map<String, SqlDialect> REGISTRY = new LinkedHashMap<>();

    static {
        MySqlDialect mysql = new MySqlDialect();
        DorisDialect doris = new DorisDialect();
        StarRocksDialect starRocks = new StarRocksDialect();
        PostgreSqlDialect postgres = new PostgreSqlDialect();
        ElasticsearchDialect elasticsearch = new ElasticsearchDialect();

        register(mysql, "MYSQL5.7");
        register(doris, "Doris");
        register(starRocks, "StarRocks", "STARROCKS");
        register(postgres, "POSTGRESQL");

        // Elasticsearch 走的是 x-pack SQL 插件的 HTTP 接口，**不是 JDBC**。
        // 它的执行路径与其它四种完全不同（见 EsSqlExecutor），
        // 所以 service 层要按 dbType 选执行器，而不是无条件用 JDBC
        register(elasticsearch, "ELASTICSEARCH", "ES");

        // 同方言的别名。它们与本尊的 SQL 方言一致，但驱动或版本不同：
        //   MYSQL5.5 —— 存量数据源的 db_type 里可能有这个值，不加会直接查不到
        //   TIDB / MARIADB / OCEANBASE —— 兼容 MySQL 协议与方言，差异点我们不用到
        register(mysql, "MYSQL5.5", "MYSQL", "TIDB", "MARIADB", "OCEANBASE");
    }

    private SqlDialects() {
    }

    private static void register(SqlDialect dialect, String... keys) {
        for (String k : keys) {
            REGISTRY.put(k.toLowerCase(Locale.ROOT), dialect);
        }
    }

    /**
     * 取方言。
     *
     * @param dbType 数据源类型，如 {@code MYSQL5.7}。大小写不敏感
     * @throws UnsupportedDialectException 类型未注册时
     */
    public static SqlDialect of(String dbType) {
        if (dbType == null || dbType.isBlank()) {
            throw new UnsupportedDialectException("数据源类型为空，无法确定 SQL 方言");
        }
        SqlDialect d = REGISTRY.get(dbType.trim().toLowerCase(Locale.ROOT));
        if (d == null) {
            throw new UnsupportedDialectException(
                    "暂不支持的数据源类型：%s。已支持：%s".formatted(dbType, supportedTypes()));
        }
        return d;
    }

    /** 是否支持该类型。供数据源管理页做前置校验，避免配完了才发现查不了。 */
    public static boolean supports(String dbType) {
        return dbType != null && REGISTRY.containsKey(dbType.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 已支持的类型清单，按注册顺序。
     *
     * <p>同一方言有多个别名时只列主名——管理页的下拉框要给人看，
     * 列出 8 个"其实一样"的选项只会让人犹豫。
     */
    public static List<String> supportedTypes() {
        return List.of("MYSQL5.7", "Doris", "StarRocks", "POSTGRESQL", "ELASTICSEARCH");
    }

    /** 类型不受支持。**不要捕获它去回落到别的方言。** */
    public static class UnsupportedDialectException extends RuntimeException {
        public UnsupportedDialectException(String message) {
            super(message);
        }
    }
}
