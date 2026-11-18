package com.liusongboyy.guarddata.service.incident;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import com.liusongboyy.guarddata.engine.incident.IncidentStateMachine;
import com.liusongboyy.guarddata.engine.incident.IncidentStatus;
import com.liusongboyy.guarddata.service.channel.ChannelRegistry;
import com.liusongboyy.guarddata.service.channel.FeishuAlertRenderer;
import com.liusongboyy.guarddata.service.channel.FeishuProperties;
import com.liusongboyy.guarddata.service.channel.IncidentCardView;
import com.liusongboyy.guarddata.service.channel.LoggingAlertSender;
import com.liusongboyy.guarddata.service.check.CheckMapper;
import com.liusongboyy.guarddata.service.check.TableMapper;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 事件合并、冷却、状态机、反馈的端到端验证（验收 A2 / A6 / A10 / A11）。
 *
 * <p>合并与冷却的规则在 {@link com.liusongboyy.guarddata.engine.incident.IncidentMerger}
 * 与 {@code CooldownPolicy} 里（纯函数、已单测）。这里的价值是**把它们与
 * Mapper 查询接起来**——那一段是纯函数测试覆盖不到的：
 * 时间窗比较写反、{@code anomaly_count} 用覆盖而不是加法、
 * 冷却看了错误的列，都只在真库上暴露。
 */
@Testcontainers
@DisplayName("事件与告警（端到端）")
class IncidentServiceIT {

    @Container
    static final MySQLContainer<?> META = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("guarddata_ask")
            .withUsername("root")
            .withPassword("test");

    private static HikariDataSource pool;
    private static IncidentService service;
    private static IncidentProperties incidentProps;
    private static ChannelRegistry registry;

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 15, 12, 0);

    @BeforeAll
    static void setUp() throws Exception {
        pool = new HikariDataSource();
        pool.setJdbcUrl(META.getJdbcUrl());
        pool.setUsername("root");
        pool.setPassword("test");
        pool.setMaximumPoolSize(4);

        runScript("sql/01-ask-datasource-table.sql");
        runScript("sql/02-check-and-metric-point.sql");
        runScript("sql/03-incident-and-alert.sql");
        runScript("sql/04-attribution.sql");
        runScript("sql/05-es-index-pattern.sql");

        SqlSessionFactory factory = new SqlSessionFactoryBean() {{
            setDataSource(pool);
            setConfiguration(cfg(pool));
        }}.getObject();
        SqlSessionTemplate template = new SqlSessionTemplate(factory);
        IncidentMapper incidentMapper = template.getMapper(IncidentMapper.class);
        TableMapper tableMapper = template.getMapper(TableMapper.class);
        CheckMapper checkMapper = template.getMapper(CheckMapper.class);

        ObjectMapper om = new ObjectMapper();
        // 只注册 log 渠道：CI 里不打扰真的飞书。
        // 飞书 renderer 仍注册，用于直接断言卡片措辞（A6）
        LoggingAlertSender log = new LoggingAlertSender();
        registry = new ChannelRegistry(
                List.of(new FeishuAlertRenderer(om), log), List.of(log));
        ChannelRegistry channels = registry;

        FeishuProperties feishuProps = new FeishuProperties();
        feishuProps.setReceiveId("test-receive");

        incidentProps = new IncidentProperties();
        incidentProps.setMergeWindow(Duration.ofMinutes(30));
        incidentProps.setCooldown(Duration.ofHours(2));
        incidentProps.setPendingLookback(Duration.ofHours(24));

        AlertDispatcher dispatcher = new AlertDispatcher(channels, feishuProps,
                incidentProps, tableMapper, checkMapper,
                template.getMapper(com.liusongboyy.guarddata.service.attribution.AttributionMapper.class));
        service = new IncidentService(incidentMapper, incidentProps, dispatcher,
                noAttribution());
    }

    private static Configuration cfg(DataSource ds) {
        Configuration c = new Configuration(
                new Environment("test", new JdbcTransactionFactory(), ds));
        c.setMapUnderscoreToCamelCase(true);
        c.addMapper(IncidentMapper.class);
        c.addMapper(TableMapper.class);
        c.addMapper(CheckMapper.class);
        c.addMapper(com.liusongboyy.guarddata.service.attribution.AttributionMapper.class);
        return c;
    }

    @AfterAll
    static void tearDown() {
        if (pool != null) {
            pool.close();
        }
    }

    @BeforeEach
    void reset() throws Exception {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            for (String t : List.of("gd_feedback", "gd_anomaly", "gd_incident",
                    "gd_audit_log", "gd_check", "gd_table", "gd_datasource")) {
                st.execute("DELETE FROM " + t);
            }
            st.execute("""
                    INSERT INTO gd_datasource (id, name, db_type, driver_class, url, username, enabled)
                    VALUES (1, 'biz', 'MYSQL5.7', 'com.mysql.cj.jdbc.Driver', 'jdbc:mysql://x', 'root', 1)""");
            st.execute("""
                    INSERT INTO gd_table (id, datasource_id, schema_name, table_name,
                                          time_column, partition_mode, is_snapshot, enabled)
                    VALUES (10, 1, 'biz', 'orders', 'dt', 'RANGE', 0, 1)""");
            st.execute("""
                    INSERT INTO gd_check (id, table_id, name, kind, column_name, metric_json,
                                          detect_json, caliber, severity, schedule_json,
                                          enabled, source)
                    VALUES (100, 10, '表行数', 'TABLE', NULL, '{"type":"ROW_COUNT"}',
                            '{}', '口径', 'FAIL', '{}', 1, 'SUGGESTED')""");
        }
    }

    /** 插入一条异常。detected_at 与 ts 相同，便于构造时间序。 */
    private static long insertAnomaly(long checkId, long tableId, LocalDateTime ts,
                                      String severity, String kind, boolean monitoring,
                                      Double value, Double baseline) throws Exception {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_anomaly
                      (check_id, table_id, run_id, ts, detected_at, severity, kind,
                       monitoring_failure, current_value, baseline_center, deviation, score,
                       score_kind, confidence)
                    VALUES (%d, %d, 1, '%s', '%s', '%s', '%s', %d, %s, %s, -0.384, -5.1,
                            'z', 'HIGH')
                    """.formatted(checkId, tableId, ts, ts, severity, kind,
                    monitoring ? 1 : 0,
                    value == null ? "NULL" : value.toString(),
                    baseline == null ? "NULL" : baseline.toString()));
            try (ResultSet rs = st.executeQuery("SELECT LAST_INSERT_ID()")) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    @Test
    @DisplayName("A2：同表多条异常合并成一个事件，3 个 MEDIUM 升为 HIGH")
    void a2MergesAnomaliesIntoOneHighIncident() throws Exception {
        LocalDateTime t = NOW.minusMinutes(20);
        insertAnomaly(100, 10, t, "MEDIUM", "ROW_COUNT_DROP", false, 123000.0, 198000.0);
        insertAnomaly(100, 10, t.plusMinutes(5), "MEDIUM", "NULL_RATE_SPIKE", false, 0.31, 0.02);
        insertAnomaly(100, 10, t.plusMinutes(10), "MEDIUM", "DISTINCT_COUNT_DROP", false,
                800.0, 900.0);

        IncidentService.MergeOutcome out = service.mergePending(NOW);

        assertEquals(1, out.newIncidents(), "三条同表异常应合成一个事件");
        List<IncidentRow> incidents = service.list(null, 10);
        assertEquals(1, incidents.size());
        assertEquals("HIGH", incidents.get(0).severity(),
                "3 个 MEDIUM 共振应升为 HIGH（需求 F4.3）");
        assertEquals(3, incidents.get(0).anomalyCount());
    }

    @Test
    @DisplayName("A6：连接失败的告警措辞是「监控失效」而不是「数据异常」")
    void a6MonitoringFailureWordingDiffers() throws Exception {
        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                true, null, null);

        service.mergePending(NOW);

        List<IncidentRow> incidents = service.list(null, 10);
        assertEquals(1, incidents.size());
        IncidentRow inc = incidents.get(0);

        FeishuAlertRenderer renderer = new FeishuAlertRenderer(new ObjectMapper());
        String failureJson = String.valueOf(
                renderer.renderMonitoringFailure(view(inc, true)).payload());
        String anomalyJson = String.valueOf(
                renderer.renderIncident(view(inc, false)).payload());

        assertTrue(failureJson.contains("监控失效"), failureJson);
        assertTrue(failureJson.contains("不代表数据有问题") || failureJson.contains("无法判断"),
                "监控失效卡必须说清这不是数据问题：" + failureJson);
        assertFalse(anomalyJson.contains("监控失效"), anomalyJson);
        assertTrue(anomalyJson.contains("当前值"), anomalyJson);

        // 视觉也必须不同：监控失效用灰色，数据异常用红色
        assertTrue(failureJson.contains("\"grey\""), "监控失效不用红色：" + failureJson);
        assertTrue(anomalyJson.contains("\"red\""), anomalyJson);
    }

    @Test
    @DisplayName("A10：连续 6 小时异常推送被冷却，但事件持续更新")
    void a10CooldownSuppressesRepeatedPushes() throws Exception {
        LocalDateTime start = NOW.minusHours(6);
        for (int i = 0; i <= 12; i++) {
            insertAnomaly(100, 10, start.plusMinutes(30L * i), "HIGH",
                    "ROW_COUNT_DROP", false, 1000.0 - i, 2000.0);
        }

        int totalPushes = 0;
        for (int i = 0; i <= 12; i++) {
            totalPushes += service.mergePending(start.plusMinutes(30L * i)).pushed();
        }

        assertTrue(totalPushes <= 4, "6 小时按 2h 冷却最多推 4 次，实际 " + totalPushes);
        assertTrue(totalPushes >= 1, "至少推一次。第一次合并就应推送——"
                + "若为 0，说明首推被同批兄弟异常按冷却挡掉了");

        List<IncidentRow> incidents = service.list(null, 10);
        assertEquals(1, incidents.size(), "13 条同表连续异常应是一个事件");
        assertEquals(13, incidents.get(0).anomalyCount(),
                "冷却期内事件仍要更新：anomaly_count 应累计（需求 F4.4）");
        assertEquals(start.plusMinutes(360), incidents.get(0).toTs());
    }

    @Test
    @DisplayName("单条异常首次合并必须推送")
    void singleAnomalyPushesOnFirstMerge() throws Exception {
        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                false, 100.0, 200.0);
        IncidentService.MergeOutcome out = service.mergePending(NOW);
        assertEquals(1, out.newIncidents());
        // 诊断：渠道是否真的被注册与可用
        assertTrue(channels().sender(LoggingAlertSender.CHANNEL).isPresent(),
                "日志渠道没注册进 registry");
        assertTrue(channels().enabledChannels().contains(LoggingAlertSender.CHANNEL),
                "日志渠道不可用：" + channels().enabledChannels());
        assertEquals(1, out.pushed(), "首次合并必须推一次");
    }

    @Test
    @DisplayName("A11：误报反馈记录并给出可调低灵敏度的建议")
    void a11FalsePositiveFeedback() throws Exception {
        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                false, 100.0, 200.0);
        service.mergePending(NOW);
        long incidentId = service.list(null, 1).get(0).id();

        String hint = service.reportFalsePositive(incidentId, "上游做了促销", "alice");

        assertTrue(hint.contains("已记录误报"), hint);
        assertTrue(hint.contains("灵敏度"), "要提示可调低灵敏度：" + hint);
        assertTrue(hint.contains("阈值"), hint);

        try (Connection c = pool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT type, reason, check_id FROM gd_feedback WHERE incident_id = "
                             + incidentId)) {
            assertTrue(rs.next(), "反馈必须落库");
            assertEquals("FALSE_POSITIVE", rs.getString("type"));
            assertEquals("上游做了促销", rs.getString("reason"));
            assertEquals(100, rs.getLong("check_id"));
        }

        // 重复反馈不重复计数（误报率分母是告警数，重复会让它虚高）
        String second = service.reportFalsePositive(incidentId, null, "bob");
        assertTrue(second.contains("已标记过误报"), second);
        try (Connection c = pool.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM gd_feedback WHERE incident_id = " + incidentId)) {
            rs.next();
            assertEquals(1, rs.getInt(1), "重复反馈不该重复计数");
        }
    }

    @Test
    @DisplayName("状态机：忽略必须填原因，终态不可再转换")
    void stateMachineEnforced() throws Exception {
        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                false, 1.0, 2.0);
        service.mergePending(NOW);
        long id = service.list(null, 1).get(0).id();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.transition(id, IncidentStateMachine.Action.IGNORE, null, "alice"));
        assertTrue(e.getMessage().contains("原因"), e.getMessage());

        assertEquals(IncidentStatus.ACKNOWLEDGED,
                service.transition(id, IncidentStateMachine.Action.ACKNOWLEDGE, null, "alice"));
        assertEquals(IncidentStatus.RESOLVED,
                service.transition(id, IncidentStateMachine.Action.RESOLVE, null, "alice"));

        assertThrows(IllegalStateException.class,
                () -> service.transition(id, IncidentStateMachine.Action.ACKNOWLEDGE,
                        null, "alice"));
    }

    @Test
    @DisplayName("不同表的异常不合并成一个事件")
    void differentTablesNotMerged() throws Exception {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_table (id, datasource_id, schema_name, table_name,
                                          time_column, partition_mode, is_snapshot, enabled)
                    VALUES (20, 1, 'biz', 'users', 'dt', 'RANGE', 0, 1)""");
            st.execute("""
                    INSERT INTO gd_check (id, table_id, name, kind, column_name, metric_json,
                                          detect_json, caliber, severity, schedule_json,
                                          enabled, source)
                    VALUES (200, 20, '表行数', 'TABLE', NULL, '{"type":"ROW_COUNT"}',
                            '{}', '口径', 'FAIL', '{}', 1, 'SUGGESTED')""");
        }
        LocalDateTime t = NOW.minusMinutes(10);
        insertAnomaly(100, 10, t, "HIGH", "ROW_COUNT_DROP", false, 1.0, 2.0);
        insertAnomaly(200, 20, t.plusMinutes(1), "HIGH", "ROW_COUNT_DROP", false, 1.0, 2.0);

        service.mergePending(NOW);

        assertEquals(2, service.list(null, 10).size(),
                "不同表是不同的事实来源，不该合并");
    }

    @Test
    @DisplayName("超出时间窗的异常开新事件")
    void outsideWindowCreatesNewIncident() throws Exception {
        insertAnomaly(100, 10, NOW.minusHours(5), "HIGH", "ROW_COUNT_DROP", false, 1.0, 2.0);
        service.mergePending(NOW.minusHours(5));

        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP", false, 1.0, 2.0);
        service.mergePending(NOW);

        assertEquals(2, service.list(null, 10).size(), "相隔 5 小时是两件事");
    }

    @Test
    @DisplayName("超出回溯窗口的旧异常不进本轮合并")
    void oldAnomaliesOutsideLookbackIgnored() throws Exception {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("""
                    INSERT INTO gd_anomaly
                      (check_id, table_id, run_id, ts, detected_at, severity, kind,
                       monitoring_failure, confidence)
                    VALUES (100, 10, 1, '2026-11-15 11:00:00', '2026-11-15 11:00:00',
                            'HIGH', 'ROW_COUNT_DROP', 0, 'HIGH')""");
        }
        // detected_at 在 NOW 前 1 小时。回溯窗设为 10 分钟时不该被拾取
        incidentProps.setPendingLookback(Duration.ofMinutes(10));
        try {
            IncidentService.MergeOutcome out = service.mergePending(NOW);
            assertEquals(0, out.newIncidents(), "超出回溯窗口的异常不该进本轮");
        } finally {
            incidentProps.setPendingLookback(Duration.ofHours(24));
        }
    }

    @Test
    @DisplayName("推送关闭时合并照常但一条都不推")
    void pushDisabledStillMerges() throws Exception {
        incidentProps.setPushEnabled(false);
        try {
            insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                    false, 1.0, 2.0);
            IncidentService.MergeOutcome out = service.mergePending(NOW);
            assertEquals(1, out.newIncidents(), "合并与推送是两件事");
            assertEquals(0, out.pushed());
        } finally {
            incidentProps.setPushEnabled(true);
        }
    }

    @Test
    @DisplayName("已合并的异常不会被下一轮重新分组")
    void linkedAnomaliesNotReprocessed() throws Exception {
        insertAnomaly(100, 10, NOW.minusMinutes(10), "HIGH", "ROW_COUNT_DROP",
                false, 1.0, 2.0);
        service.mergePending(NOW);
        long incidentId = service.list(null, 1).get(0).id();

        // 再跑一轮：没有待处理异常，事件数不该变
        IncidentService.MergeOutcome second = service.mergePending(NOW.plusMinutes(1));
        assertEquals(0, second.newIncidents());
        assertEquals(1, service.list(null, 10).size());
        assertEquals(1, service.list(null, 1).get(0).anomalyCount(),
                "重复合并不该把计数翻倍");
        assertEquals(incidentId, service.list(null, 1).get(0).id());
    }

    @Test
    @DisplayName("不存在的事件返回 404 业务错误")
    void missingIncidentIsBusinessError() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.detail(99999));
        assertEquals(40400, e.code());
    }

    private static ChannelRegistry channels() {
        return registry;
    }

    private static IncidentCardView view(IncidentRow inc, boolean monitoring) {
        return new IncidentCardView(inc.id(), "订单表：表行数", inc.severity(), monitoring,
                "orders", "表行数", "123000", "198000", "-38.4%", "z=-5.10",
                "行数低于基线", "HIGH", "2026-11-15 起", inc.anomalyCount(),
                List.of(), null, null);
    }

    private static void runScript(String file) throws Exception {
        Path path = Path.of(file);
        if (!Files.exists(path)) {
            path = Path.of("..", file);
        }
        String script = Files.readString(path);
        try (Connection c = META.createConnection(""); Statement st = c.createStatement()) {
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
