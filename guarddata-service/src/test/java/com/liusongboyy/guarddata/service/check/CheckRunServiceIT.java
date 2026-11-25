package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.datasource.DatasourceConfigSource;
import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import com.liusongboyy.guarddata.engine.datasource.DatasourceRegistry;
import com.liusongboyy.guarddata.engine.datasource.PasswordCipher;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.service.channel.ChannelRegistry;
import com.liusongboyy.guarddata.service.channel.FeishuAlertRenderer;
import com.liusongboyy.guarddata.service.channel.FeishuProperties;
import com.liusongboyy.guarddata.service.channel.LoggingAlertSender;
import com.liusongboyy.guarddata.service.datasource.DatasourceMapper;
import com.liusongboyy.guarddata.service.incident.AlertDispatcher;
import com.liusongboyy.guarddata.service.incident.IncidentMapper;
import com.liusongboyy.guarddata.service.incident.IncidentProperties;
import com.liusongboyy.guarddata.service.incident.IncidentService;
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
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 检查执行的端到端验证：**M1 的出口标准**。
 *
 * <p>「手工触发一条检查，得到判定并能在库里看到指标点」。
 * 这里真的建两张库：{@code guarddata_ask}（配置 + 指标点）与被监控的
 * 业务库（{@code biz}）；真的跑一条 SQL；真的读回 {@code gd_metric_point}。
 *
 * <h2>为什么不用 Mock</h2>
 *
 * <p>这条链路上每一个环节都有"看起来对但结果是错的"失败形态：
 * 参数错位、时间条件写成闭区间、DECIMAL 被 double 污染、
 * upsert 的唯一键写错导致补跑变追加。Mock 能把它们全部掩盖掉。
 */
@Testcontainers
@DisplayName("检查执行（端到端）")
class CheckRunServiceIT {

    /** 配置库 + 指标点库。 */
    @Container
    static final MySQLContainer<?> META = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("guarddata_ask")
            .withUsername("root")
            .withPassword("test");

    /** 被监控的业务库。与被监控系统隔离。 */
    @Container
    static final MySQLContainer<?> BIZ = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("biz")
            .withUsername("root")
            .withPassword("test");

    private static HikariDataSource metaPool;
    private static HikariDataSource bizPool;
    private static CheckRunService service;
    private static DatasourceMapper datasourceMapper;
    private static CheckMapper checkMapper;
    private static MetricPointMapper pointMapper;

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

        // 建配置库
        runScript(META, "sql/01-ask-datasource-table.sql");
        runScript(META, "sql/02-check-and-metric-point.sql");
        runScript(META, "sql/03-incident-and-alert.sql");
        runScript(META, "sql/04-attribution.sql");
        runScript(META, "sql/05-es-index-pattern.sql");

        // 建业务表：10 行，region 有空值
        try (Connection c = bizPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE orders (
                      id     BIGINT        NOT NULL PRIMARY KEY,
                      dt     DATE          NOT NULL,
                      region VARCHAR(20)   NULL,
                      amount DECIMAL(12,2) NULL
                    )""");
            st.execute("""
                    INSERT INTO orders (id, dt, region, amount) VALUES
                    (1,'2026-11-14','华东',10.00),
                    (2,'2026-11-14','华东',20.00),
                    (3,'2026-11-14','华南',30.00),
                    (4,'2026-11-14',NULL  ,40.00),
                    (5,'2026-11-14','华北',50.00),
                    (6,'2026-11-15','华东',60.00),
                    (7,'2026-11-15','华南',70.00),
                    (8,'2026-11-15',NULL  ,80.00),
                    (9,'2026-11-15','华东',90.00),
                    (10,'2026-11-15','华北',100.00)
                    """);
        }

        // MyBatis
        SqlSessionFactory factory = new SqlSessionFactoryBean() {{
            setDataSource(metaPool);
            setConfiguration(mybatisConfiguration(metaPool));
        }}.getObject();
        assertNotNull(factory);
        SqlSessionTemplate template = new SqlSessionTemplate(factory);
        datasourceMapper = template.getMapper(DatasourceMapper.class);
        checkMapper = template.getMapper(CheckMapper.class);
        pointMapper = template.getMapper(MetricPointMapper.class);
        TableMapper tableMapper = template.getMapper(TableMapper.class);
        IncidentMapper incidentMapper = template.getMapper(IncidentMapper.class);

        // engine 的 DatasourceRegistry 指向业务库
        DatasourceConfigSource config = new DatasourceConfigSource() {
            @Override
            public List<DatasourceDef> enabledDatasources() {
                return List.of(new DatasourceDef(1, "biz", "MYSQL5.7",
                        "com.mysql.cj.jdbc.Driver", BIZ.getJdbcUrl(), "root", true));
            }

            @Override
            public String encryptedPassword(long datasourceId) {
                return new PasswordCipher(SECRET).encrypt("test");
            }
        };
        DatasourceRegistry registry = new DatasourceRegistry(config,
                new PasswordCipher(SECRET));
        SqlExecutor executor = new SqlExecutor(registry);

        // 告警渠道只注册日志与飞书渲染（不真的发飞书），
        // 这样 ERROR/FAIL 会写到 gd_anomaly，但不打扰外部系统
        ObjectMapper om = new ObjectMapper();
        LoggingAlertSender log = new LoggingAlertSender();
        ChannelRegistry channels = new ChannelRegistry(
                List.of(new FeishuAlertRenderer(om), log), List.of(log));
        IncidentProperties incidentProps = new IncidentProperties();
        AlertDispatcher dispatcher = new AlertDispatcher(channels, new FeishuProperties(),
                incidentProps, tableMapper, checkMapper,
                template.getMapper(com.liusongboyy.guarddata.service.attribution.AttributionMapper.class));
        IncidentService incidentService = new IncidentService(incidentMapper,
                incidentProps, dispatcher, noAttribution());

        // 结构变更检查依赖元数据读取，但本 IT 里没有真实的 MetaReader 装配；
        // 它不参与被验证的路径（本类测的是 SQL 渲染与判定），传一个空实现即可
        service = new CheckRunService(checkMapper, tableMapper, datasourceMapper, pointMapper,
                new CheckSpecParser(om), executor, om, incidentService,
                nullSchemaChange(), template.getMapper(EnumSetMapper.class));
    }

    /**
     * 本 IT 不测结构变更（那需要真实 MetaReader），传 null 即可。
     *
     * <p>{@code runSchemaChange} 分支在本类里不会被触发——
     * 所有用例的 metric_json 都是数值型。
     */
    private static SchemaChangeService nullSchemaChange() {
        return null;
    }

    private static Configuration mybatisConfiguration(DataSource ds) {
        Configuration cfg = new Configuration(
                new Environment("test", new JdbcTransactionFactory(), ds));
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(DatasourceMapper.class);
        cfg.addMapper(CheckMapper.class);
        cfg.addMapper(TableMapper.class);
        cfg.addMapper(EnumSetMapper.class);
        cfg.addMapper(MetricPointMapper.class);
        cfg.addMapper(IncidentMapper.class);
        cfg.addMapper(com.liusongboyy.guarddata.service.attribution.AttributionMapper.class);
        return cfg;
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
    void resetData() throws Exception {
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM gd_anomaly");
            st.execute("DELETE FROM gd_incident");
            st.execute("DELETE FROM gd_metric_point");
            st.execute("DELETE FROM gd_check_run");
            st.execute("DELETE FROM gd_check");
            st.execute("DELETE FROM gd_table");
            st.execute("DELETE FROM gd_datasource");
        }
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_datasource (id, name, db_type, driver_class, url, username, enabled)
                    VALUES (1, 'biz', 'MYSQL5.7', 'com.mysql.cj.jdbc.Driver',
                            '%s', 'root', 1)""".formatted(BIZ.getJdbcUrl()));
            st.execute("""
                    INSERT INTO gd_table (id, datasource_id, schema_name, table_name,
                                          time_column, partition_mode, is_snapshot, enabled)
                    VALUES (1, 1, 'biz', 'orders', 'dt', 'RANGE', 0, 1)""");
        }
    }

    /** 插一条检查，返回 id。 */
    private long insertCheck(String metricJson, String detectJson) throws Exception {
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_check
                      (table_id, name, kind, column_name, metric_json, detect_json,
                       caliber, severity, schedule_json, enabled, source)
                    VALUES (1, 'check-%d', 'COLUMN', 'region', '%s', '%s',
                            '测试口径', 'FAIL', '{}', 1, 'MANUAL')
                    """.formatted(System.nanoTime(), metricJson.replace("'", "''"),
                    detectJson.replace("'", "''")));
            try (ResultSet rs = st.executeQuery("SELECT LAST_INSERT_ID()")) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    @DisplayName("出口标准：跑通 行数检查 → 判定 → 指标点落库")
    void rowCountEndToEnd() throws Exception {
        long checkId = insertCheck("{\"type\":\"ROW_COUNT\"}", "{\"mode\":\"AUTO\"}");

        CheckRunService.RunResult r = service.runOnce(checkId, LocalDate.of(2026, 11, 14));

        // 11-14 有 5 行。历史为空 → OBSERVING，但仍要有判定与执行记录
        assertEquals("OBSERVING", r.status(), "无历史时只观察");
        assertEquals(5.0, r.value(), 1e-9);
        assertTrue(r.metricPointWritten(), "OBSERVING 也写指标点（只记录不判定）");

        // 指标点真的在库里
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT value FROM gd_metric_point WHERE check_id = " + checkId)) {
            assertTrue(rs.next(), "指标点必须落库");
            assertEquals(0, new BigDecimal("5").compareTo(rs.getBigDecimal("value")));
            assertFalse(rs.next(), "只应有一条");
        }

        // 执行记录带上了实际执行的 SQL
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT executed_sql, status FROM gd_check_run WHERE check_id = "
                             + checkId)) {
            assertTrue(rs.next());
            String sql = rs.getString("executed_sql");
            assertTrue(sql.contains("COUNT(*)"), sql);
            assertTrue(sql.contains("`dt` >= '2026-11-14'"), "参数应被内联进审计 SQL：" + sql);
            assertTrue(sql.contains("`dt` < '2026-11-15'"), "左闭右开：" + sql);
            assertEquals("OBSERVING", rs.getString("status"));
        }
    }

    @Test
    @DisplayName("攒够历史后异常会被判 FAIL")
    void anomalyDetectedAfterHistory() throws Exception {
        long checkId = insertCheck("{\"type\":\"ROW_COUNT\"}", "{\"mode\":\"AUTO\"}");

        // 直接灌 8 个历史点（值 100±1）。
        // **不要先跑 runOnce 攒历史**：业务表只有 11-14 与 11-15 两天有数据，
        // 更早的日期跑出来是 ERROR（不写点），而 11-15 已经有一条真实值 5 的点，
        // 手工再插会撞唯一键 (check_id, ts)
        for (int i = 8; i >= 1; i--) {
            try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
                st.execute("""
                        INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                        VALUES (%d, '2026-11-0%d 00:00:00', NOW(), %d, 1)"""
                        .formatted(checkId, i, 100 + (i % 3)));
            }
        }

        // 11-14 真实值 5，历史中心约 101 → z 极大 → FAIL
        CheckRunService.RunResult r = service.runOnce(checkId, LocalDate.of(2026, 11, 14));

        assertEquals("FAIL", r.status(), "5 对 100 的基线，应判 FAIL。triggeredBy=" + r.triggeredBy());
        assertTrue(r.triggeredBy().contains("z"), r.triggeredBy());
        // 基线说明要能回答"这条基线是怎么算的"（需求 F8.4）
        assertTrue(r.baselineDesc().contains("8 个历史点"), r.baselineDesc());
        assertTrue(r.baselineDesc().contains("中心"), r.baselineDesc());
    }

    @Test
    @DisplayName("补跑同一业务时间是覆盖而不是追加")
    void rerunOverwrites() throws Exception {
        long checkId = insertCheck("{\"type\":\"ROW_COUNT\"}", "{\"mode\":\"AUTO\"}");
        LocalDate day = LocalDate.of(2026, 11, 14);

        service.runOnce(checkId, day);
        service.runOnce(checkId, day);
        service.runOnce(checkId, day);

        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) AS n FROM gd_metric_point WHERE check_id = " + checkId)) {
            rs.next();
            assertEquals(1, rs.getInt("n"), "唯一键 (check_id, ts) 必须让补跑覆盖");
        }
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) AS n FROM gd_check_run WHERE check_id = " + checkId)) {
            rs.next();
            assertEquals(1, rs.getInt("n"), "执行记录同样只能有一条");
        }
    }

    @Test
    @DisplayName("执行失败是 ERROR，不写指标点")
    void executionFailureIsErrorNotPass() throws Exception {
        // 时间列写成一个不存在的列，SQL 会报错
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE gd_table SET time_column = 'no_such_column' WHERE id = 1");
        }
        long checkId = insertCheck("{\"type\":\"ROW_COUNT\"}", "{\"mode\":\"AUTO\"}");

        CheckRunService.RunResult r = service.runOnce(checkId, LocalDate.of(2026, 11, 14));

        assertEquals("ERROR", r.status(), "执行失败绝不能是 PASS");
        assertFalse(r.metricPointWritten(), "ERROR 不产生指标点——否则基线里混进 0");

        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) AS n FROM gd_metric_point WHERE check_id = " + checkId)) {
            rs.next();
            assertEquals(0, rs.getInt("n"));
        }
        // 但执行记录要在，且带失败原因
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT status, error_message FROM gd_check_run WHERE check_id = "
                             + checkId)) {
            assertTrue(rs.next(), "ERROR 也要留执行记录，否则'没跑过'与'跑失败了'分不开");
            assertEquals("ERROR", rs.getString("status"));
            assertNotNull(rs.getString("error_message"));
        }
    }

    @Test
    @DisplayName("空值率检查：分母是总行数")
    void nullRateUsesTotalRows() throws Exception {
        // 11-14 共 5 行，region 有 1 个 NULL → 20%
        long checkId = insertCheck("{\"type\":\"NULL_RATE\"}", "{\"mode\":\"FIXED\"}");

        CheckRunService.RunResult r = service.runOnce(checkId, LocalDate.of(2026, 11, 14));

        assertEquals(0.2, r.value(), 1e-9, "1/5 = 0.2。分母若是非空行数会算成 1/4 = 0.25");
    }

    @Test
    @DisplayName("停用的检查拒绝执行")
    void disabledCheckRejected() throws Exception {
        long checkId = insertCheck("{\"type\":\"ROW_COUNT\"}", "{}");
        try (Connection c = metaPool.getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE gd_check SET enabled = 0 WHERE id = " + checkId);
        }
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.runOnce(checkId, LocalDate.of(2026, 11, 14)));
        assertEquals(40902, e.code());
    }

    @Test
    @DisplayName("坏 JSON 报配置错误而不是 500")
    void badJsonIsBusinessError() throws Exception {
        long checkId = insertCheck("{not json}", "{}");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.runOnce(checkId, LocalDate.of(2026, 11, 14)));
        assertEquals(40001, e.code());
        assertTrue(e.getMessage().contains("metric_json"), e.getMessage());
        // message 要带检查名与 id，否则管理员不知道去改哪一条
        assertTrue(e.getMessage().contains("id=" + checkId), e.getMessage());
    }

    @Test
    @DisplayName("自定义 SQL 表达式能真的渲染并执行")
    void expressionMetricRuns() throws Exception {
        // EXPRESSION 在 M3 之后实现了：不再拒绝，而是真的渲染并执行。
        // 业务表 orders 的 amount 在 11-14 有 4 条非空（10/20/30/40 中的一部分）
        long checkId = insertCheck(
                "{\"type\":\"EXPRESSION\",\"expr\":\"SUM(amount)\"}", "{}");

        CheckRunService.RunResult r = service.runOnce(checkId, LocalDate.of(2026, 11, 14));

        // 时间条件由系统注入——SQL 里必须出现 dt 范围
        assertTrue(r.sql().contains("SUM(amount)"), r.sql());
        assertTrue(r.sql().contains("`dt` >="), "时间条件必须系统注入：" + r.sql());
        assertTrue(r.sql().contains("`dt` <"), r.sql());
        // 首次执行没有历史 → OBSERVING，但值要算出来
        assertEquals("OBSERVING", r.status(), r.triggeredBy());
        assertNotNull(r.value(), "表达式应算出值");
    }

    @Test
    @DisplayName("仍未实现的指标类型显式拒绝，不返回假数字")
    void unimplementedMetricRejected() throws Exception {
        long checkId = insertCheck("{\"type\":\"ENUM_SET\"}", "{}");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.runOnce(checkId, LocalDate.of(2026, 11, 14)));
        assertTrue(e.getMessage().contains("尚未实现"), e.getMessage());
    }

    private static void runScript(MySQLContainer<?> container, String file) throws Exception {
        Path path = Path.of(file);
        if (!Files.exists(path)) {
            path = Path.of("..", file);
        }
        String script = Files.readString(path);
        try (Connection c = container.createConnection("");
             Statement st = c.createStatement()) {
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

    /** 测试里不归因：归因会打真业务库，而这两个 IT 只验证合并/执行本身。 */
    private static org.springframework.beans.factory.ObjectProvider<
            com.liusongboyy.guarddata.service.incident.AttributionTrigger> noAttribution() {
        return new org.springframework.beans.factory.ObjectProvider<>() {
            @Override
            public com.liusongboyy.guarddata.service.incident.AttributionTrigger getObject() {
                return null;
            }

            @Override
            public com.liusongboyy.guarddata.service.incident.AttributionTrigger getIfAvailable() {
                return null;
            }
        };
    }
}
