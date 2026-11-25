package com.liusongboyy.guarddata.service.attribution;

import com.liusongboyy.guarddata.engine.datasource.DatasourceConfigSource;
import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import com.liusongboyy.guarddata.engine.datasource.DatasourceRegistry;
import com.liusongboyy.guarddata.engine.datasource.PasswordCipher;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.service.check.CheckMapper;
import com.liusongboyy.guarddata.service.check.TableMapper;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import com.liusongboyy.guarddata.service.incident.IncidentMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 归因端到端（验收 A3 / A4 / A5）。
 *
 * <p>两个真库：配置库（gd_attribution 等）与业务库（被监控的表）。
 * 归因的价值全在"能不能真的从数据里找出那个切片"，
 * 而这一点只有真 SQL 能验证——mock 的 GROUP BY 会返回写死的结果。
 */
@Testcontainers
@DisplayName("归因（端到端）")
class AttributionServiceIT {

    @Container
    static final MySQLContainer<?> META = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("guarddata_ask")
            .withUsername("root")
            .withPassword("test");

    @Container
    static final MySQLContainer<?> BIZ = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("biz")
            .withUsername("root")
            .withPassword("test");

    private static HikariDataSource metaPool;
    private static HikariDataSource bizPool;
    private static AttributionService service;
    private static final String SECRET = "a-test-secret-with-enough-length";

    @BeforeAll
    static void setUp() throws Exception {
        metaPool = new HikariDataSource();
        metaPool.setJdbcUrl(META.getJdbcUrl());
        metaPool.setUsername("root");
        metaPool.setPassword("test");
        metaPool.setMaximumPoolSize(4);

        bizPool = new HikariDataSource();
        bizPool.setJdbcUrl(BIZ.getJdbcUrl());
        bizPool.setUsername("root");
        bizPool.setPassword("test");
        bizPool.setMaximumPoolSize(4);

        for (String f : List.of("sql/01-ask-datasource-table.sql",
                "sql/02-check-and-metric-point.sql",
                "sql/03-incident-and-alert.sql",
                "sql/04-attribution.sql",
                "sql/05-es-index-pattern.sql")) {
            runScript(META, f);
        }

        SqlSessionFactory factory = new SqlSessionFactoryBean() {{
            setDataSource(metaPool);
            setConfiguration(cfg(metaPool));
        }}.getObject();
        SqlSessionTemplate t = new SqlSessionTemplate(factory);

        DatasourceConfigSource config = new DatasourceConfigSource() {
            @Override
            public List<DatasourceDef> enabledDatasources() {
                return List.of(new DatasourceDef(1, "biz", "MYSQL5.7",
                        "com.mysql.cj.jdbc.Driver", BIZ.getJdbcUrl(), "root", true));
            }

            @Override
            public String encryptedPassword(long id) {
                return new PasswordCipher(SECRET).encrypt("test");
            }
        };
        SqlExecutor executor = new SqlExecutor(
                new DatasourceRegistry(config, new PasswordCipher(SECRET)));

        service = new AttributionService(
                t.getMapper(IncidentMapper.class),
                t.getMapper(AttributionMapper.class),
                t.getMapper(TableMapper.class),
                t.getMapper(CheckMapper.class),
                t.getMapper(DatasourceMapper.class),
                executor,
                t.getMapper(com.liusongboyy.guarddata.service.check.MetricPointMapper.class),
                // 本 IT 不测假设生成（那需要模型），给一个"永远拿不到"的 provider
                noModel());
    }

    /**
     * 永远拿不到模型的 ObjectProvider。
     *
     * <p>用 Mockito mock 而不是手写实现：{@code ObjectProvider} 有十几个
     * 默认方法，逐个实现只会让测试文件变长。这个桩只需要
     * {@code getIfAvailable()} 返回 null（Mockito 的默认行为）。
     *
     * <p>本 IT 测的是归因的确定性部分（L1/L2/L3 与取数），假设生成走
     * 降级路径——那在 {@code HypothesisWriterTest} 里有独立覆盖。
     */
    @SuppressWarnings("unchecked")
    private static org.springframework.beans.factory.ObjectProvider<
            com.liusongboyy.guarddata.engine.hypothesis.HypothesisSource> noModel() {
        return org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
    }

    private static Configuration cfg(DataSource ds) {
        Configuration c = new Configuration(
                new Environment("test", new JdbcTransactionFactory(), ds));
        c.setMapUnderscoreToCamelCase(true);
        c.addMapper(IncidentMapper.class);
        c.addMapper(AttributionMapper.class);
        c.addMapper(TableMapper.class);
        c.addMapper(CheckMapper.class);
        c.addMapper(DatasourceMapper.class);
        c.addMapper(com.liusongboyy.guarddata.service.check.MetricPointMapper.class);
        return c;
    }

    @AfterAll
    static void tearDown() {
        if (metaPool != null) {
            metaPool.close();
        }
        if (bizPool != null) {
            bizPool.close();
        }
    }

    @BeforeEach
    void reset() throws Exception {
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            for (String tbl : List.of("gd_attribution", "gd_feedback", "gd_anomaly",
                    "gd_incident", "gd_audit_log", "gd_check", "gd_table_column",
                    "gd_table", "gd_datasource")) {
                st.execute("DELETE FROM " + tbl);
            }
            st.execute("""
                    INSERT INTO gd_datasource (id, name, db_type, driver_class, url, username, enabled)
                    VALUES (1, 'biz', 'MYSQL5.7', 'com.mysql.cj.jdbc.Driver', '%s', 'root', 1)"""
                    .formatted(BIZ.getJdbcUrl()));
            st.execute("""
                    INSERT INTO gd_table (id, datasource_id, schema_name, table_name,
                                          time_column, partition_mode, is_snapshot, enabled)
                    VALUES (10, 1, 'biz', 'orders', 'dt', 'RANGE', 0, 1)""");
        }
    }

    /** 在业务库里建表并灌两期数据。 */
    private static void seedOrders(String regionDistributionSql) throws Exception {
        try (Connection c = bizPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS orders");
            st.execute("""
                    CREATE TABLE orders (
                      id     BIGINT      NOT NULL PRIMARY KEY,
                      dt     DATE        NOT NULL,
                      region VARCHAR(20) NULL,
                      status VARCHAR(20) NOT NULL
                    )""");
            st.execute(regionDistributionSql);
        }
    }

    private static long insertCheck(long id, String name, String column, String metricJson)
            throws Exception {
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_check (id, table_id, name, kind, column_name, metric_json,
                                          detect_json, caliber, severity, schedule_json,
                                          enabled, source)
                    VALUES (%d, 10, '%s', '%s', %s, '%s', '{}', '口径', 'FAIL', '{}', 1, 'SUGGESTED')
                    """.formatted(id, name, column == null ? "TABLE" : "COLUMN",
                    column == null ? "NULL" : "'" + column + "'",
                    metricJson));
            return id;
        }
    }

    private static void seedDimension(String column, long cardinality) throws Exception {
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_table_column
                      (table_id, column_name, ordinal_position, data_type, nullable, primary_key,
                       distinct_count, total_rows, dimension_candidate, dimension_rank,
                       dimension_selected)
                    VALUES (10, '%s', 1, 'varchar(20)', 1, 0, %d, 1000, 1, 1, 1)"""
                    .formatted(column, cardinality));
        }
    }

    private static long seedIncident(String kind, double deviation, String metricJson,
                                     String column) throws Exception {
        long checkId = insertCheck(200, "检查", column, metricJson);
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_anomaly
                      (check_id, table_id, run_id, ts, detected_at, severity, kind,
                       monitoring_failure, deviation, score, score_kind, confidence)
                    VALUES (%d, 10, 1, '2026-11-15 00:00:00', NOW(), 'HIGH', '%s', 0,
                            %s, -5.1, 'z', 'HIGH')"""
                    .formatted(checkId, kind, deviation));
            long anomalyId;
            try (ResultSet rs = st.executeQuery("SELECT LAST_INSERT_ID()")) {
                rs.next();
                anomalyId = rs.getLong(1);
            }
            st.execute("""
                    INSERT INTO gd_incident (id, table_id, severity, status, from_ts, to_ts,
                                             anomaly_count, title)
                    VALUES (500, 10, 'HIGH', 'OPEN', '2026-11-15 00:00:00',
                            '2026-11-15 00:00:00', 1, '测试事件')""");
            st.execute("UPDATE gd_anomaly SET incident_id = 500 WHERE id = " + anomalyId);
            return 500;
        }
    }

    @Test
    @DisplayName("A4：华东贡献 82% 的降幅，归因定位到华东")
    void a4FindsEastRegion() throws Exception {
        // 基期 11-08（周六）华东 500/华南 300/华北 200
        // 本期 11-15（周六）华东 190/华南 280/华北 150
        seedOrders("""
                INSERT INTO orders (id, dt, region, status) VALUES
                (1,'2026-11-08','华东','PAID'),(2,'2026-11-08','华东','PAID'),
                (3,'2026-11-08','华南','PAID'),(4,'2026-11-08','华北','PAID')
                """);
        // 用更细的插入来精确控制分布
        try (Connection c = bizPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM orders");
            insertBulk(st, "2026-11-08", "华东", 500, 1000);
            insertBulk(st, "2026-11-08", "华南", 300, 2000);
            insertBulk(st, "2026-11-08", "华北", 200, 3000);
            insertBulk(st, "2026-11-15", "华东", 190, 4000);
            insertBulk(st, "2026-11-15", "华南", 280, 5000);
            insertBulk(st, "2026-11-15", "华北", 150, 6000);
        }
        seedDimension("region", 3);
        long incidentId = seedIncident("METRIC_DEVIATION", -0.38,
                "{\"type\":\"ROW_COUNT\"}", null);

        AttributionService.AttributionRow row = service.doAttribute(incidentId);

        assertEquals("COMPLETE", row.status(), "应正常完成：" + row.stopReason());
        assertNotNull(row.findingsJson());
        assertTrue(row.findingsJson().contains("华东"),
                "必须定位到华东：" + row.findingsJson());
        // EP 应在 0.8 左右
        assertTrue(row.findingsJson().contains("\"EP\""), row.findingsJson());
    }

    @Test
    @DisplayName("A5：降幅分散时不编具体原因")
    void a5DispersedAcrossSlices() throws Exception {
        seedOrders("""
                INSERT INTO orders (id, dt, region, status) VALUES
                (1,'2026-11-08','A','PAID'),(2,'2026-11-15','A','PAID')
                """);
        try (Connection c = bizPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM orders");
            // 5 个区各降 15%
            int id = 1;
            for (String region : List.of("A", "B", "C", "D", "E")) {
                insertBulk(st, "2026-11-08", region, 100, id * 1000);
                insertBulk(st, "2026-11-15", region, 85, id * 1000 + 500);
                id++;
            }
        }
        seedDimension("region", 5);
        long incidentId = seedIncident("METRIC_DEVIATION", -0.15,
                "{\"type\":\"ROW_COUNT\"}", null);

        AttributionService.AttributionRow row = service.doAttribute(incidentId);

        assertTrue(row.findingsJson().contains("分散"),
                "降幅分散时必须明说，不能编一个具体原因：" + row.findingsJson());
    }

    @Test
    @DisplayName("无维度候选时是 NOT_APPLICABLE 而不是 FAILED")
    void noDimensionsIsNotApplicable() throws Exception {
        seedOrders("""
                INSERT INTO orders (id, dt, region, status) VALUES
                (1,'2026-11-08','A','PAID'),(2,'2026-11-15','A','PAID')
                """);
        // 不插维度
        long incidentId = seedIncident("ROW_COUNT_DROP", -0.5,
                "{\"type\":\"ROW_COUNT\"}", null);

        AttributionService.AttributionRow row = service.doAttribute(incidentId);

        assertEquals("NOT_APPLICABLE", row.status(),
                "无维度可下钻是'不适用'，不是'坏了'：" + row.stopReason());
    }

    @Test
    @DisplayName("归因结果落库且重复归因覆盖而不是追加")
    void attributionIsIdempotent() throws Exception {
        seedOrders("""
                INSERT INTO orders (id, dt, region, status) VALUES
                (1,'2026-11-08','A','PAID'),(2,'2026-11-15','A','PAID')
                """);
        seedDimension("region", 2);
        long incidentId = seedIncident("METRIC_DEVIATION", -0.3,
                "{\"type\":\"ROW_COUNT\"}", null);

        service.doAttribute(incidentId);
        service.doAttribute(incidentId);

        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM gd_attribution WHERE incident_id = " + incidentId)) {
            rs.next();
            assertEquals(1, rs.getInt(1), "同一异常重复归因应覆盖");
        }
    }

    @Test
    @DisplayName("报错要能指向不存在的事件")
    void missingIncident() {
        var e = assertThrows(com.liusongboyy.guarddata.common.core.exception.BusinessException.class,
                () -> service.attribute(99999));
        assertEquals(40400, e.code());
    }

    /** 批量灌行。 */
    private static void insertBulk(Statement st, String dt, String region, int count, int startId)
            throws Exception {
        StringBuilder sb = new StringBuilder(
                "INSERT INTO orders (id, dt, region, status) VALUES ");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("(").append(startId + i).append(",'").append(dt).append("','")
                    .append(region).append("','PAID')");
            if (i % 500 == 499) {
                st.execute(sb.toString());
                sb = new StringBuilder("INSERT INTO orders (id, dt, region, status) VALUES ");
            }
        }
        if (sb.length() > 60) {
            st.execute(sb.toString());
        }
    }

    private static void runScript(MySQLContainer<?> container, String file) throws Exception {
        Path path = Path.of(file);
        if (!Files.exists(path)) {
            path = Path.of("..", file);
        }
        String script = Files.readString(path);
        try (Connection c = container.createConnection(""); Statement st = c.createStatement()) {
            StringBuilder cur = new StringBuilder();
            for (String line : script.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                    continue;
                }
                cur.append(line).append('\n');
                if (trimmed.endsWith(";")) {
                    st.execute(cur.toString());
                    cur.setLength(0);
                }
            }
        }
    }
}
