package com.liusongboyy.guarddata.engine.schema;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code sql/} 下的 DDL 在真实 MySQL 8.4 上验证。
 *
 * <h2>为什么 DDL 也要测</h2>
 *
 * <p>DDL 的错误方向都是"部署时才炸"：唯一键少了、类型不兼容、
 * {@code COMMENT} 里有个没转义的单引号。而到那时才发现，
 * 意味着已经有人按它建过库了。
 *
 * <h2>幂等性是硬要求</h2>
 *
 * <p>docs/local-dev.md 里写着「两个脚本都是幂等的，可以重复执行」——
 * 那是个对外承诺。脚本跑两遍必须不报错，否则"重跑一次建库"就变成了
 * "先手动清库"。
 */
@Testcontainers
@DisplayName("guarddata_ask DDL（真库）")
class AskSchemaIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("guarddata_ask")
            .withUsername("root")
            .withPassword("test");

    private static Path sqlDir() {
        // mvn 的工作目录是模块目录，仓库根在上一级
        Path direct = Path.of("sql");
        return Files.isDirectory(direct) ? direct : Path.of("..", "sql");
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", "test");
    }

    private static void runScript(Connection c, String file) throws Exception {
        String script = Files.readString(sqlDir().resolve(file));
        List<String> statements = splitStatements(script);
        try (Statement st = c.createStatement()) {
            for (String s : statements) {
                if (!s.isBlank()) {
                    st.execute(s);
                }
            }
        }
    }

    /**
     * 按分号切分。
     *
     * <p>DDL 里没有存储过程，所以这个朴素切分是安全的——
     * 有存储过程时要用 {@code DELIMITER} 处理，那时再换实现。
     * 注释行先剔掉：{@code COMMENT} 字符串里可能出现 {@code --}，
     * 但行首的 {@code --} 一定是注释。
     */
    private static List<String> splitStatements(String script) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String line : script.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            cur.append(line).append('\n');
            if (trimmed.endsWith(";")) {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString());
        }
        return out;
    }

    private static void createAll(Connection c) throws Exception {
        runScript(c, "01-ask-datasource-table.sql");
        runScript(c, "02-check-and-metric-point.sql");
        runScript(c, "03-incident-and-alert.sql");
        runScript(c, "04-attribution.sql");
        runScript(c, "05-es-index-pattern.sql");
        runScript(c, "07-anomaly-unique.sql");
        runScript(c, "08-fix-column-ordinal.sql");
        runScript(c, "09-enum-set-snapshot.sql");
        runScript(c, "10-normalize-schedule.sql");
        runScript(c, "11-quartz-tables.sql");
    }

    @Test
    @DisplayName("两个脚本都能跑通且重复执行不报错")
    void scriptsAreIdempotent() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            assertDoesNotThrow(() -> createAll(c), "第二遍必须也成功——docs/local-dev.md 承诺了幂等");
        }
    }

    @Test
    @DisplayName("三张新表都建出来了")
    void newTablesExist() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            for (String table : List.of("gd_check", "gd_check_run", "gd_metric_point",
                    "gd_anomaly", "gd_incident", "gd_feedback", "gd_audit_log",
                    "gd_attribution")) {
                assertTrue(tableExists(c, table), "缺表 " + table);
            }
        }
    }

    @Test
    @DisplayName("指标点的唯一键是 (check_id, ts)：补跑覆盖而不是追加")
    void metricPointUniqueKeyIsBusinessTime() throws Exception {
        try (Connection c = connect()) {
            createAll(c);

            try (Statement st = c.createStatement()) {
                st.execute("""
                        INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                        VALUES (1, '2026-11-14 00:00:00', '2026-11-14 06:00:00', 100, 1)""");
            }
            // 同一业务时间、不同采集时间、不同值：必须被唯一键拦下
            SQLException dup = assertThrows(SQLException.class, () -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                            VALUES (1, '2026-11-14 00:00:00', '2026-11-15 06:00:00', 999, 2)""");
                }
            });
            assertTrue(dup.getMessage().toLowerCase().contains("duplicate"),
                    "应是被唯一键拦下，实际：" + dup.getMessage());

            // 不同 check 的同一业务时间可以共存
            assertDoesNotThrow(() -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                            VALUES (2, '2026-11-14 00:00:00', '2026-11-14 06:00:00', 100, 1)""");
                }
            });
        }
    }

    @Test
    @DisplayName("检查口径是 NOT NULL：口径分叉必须可见")
    void caliberIsRequired() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            assertThrows(SQLException.class, () -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_check
                              (table_id, name, kind, metric_json, detect_json, caliber, schedule_json)
                            VALUES (1, 'x', 'TABLE', '{}', '{}', NULL, '{}')""");
                }
            }, "caliber 为 NULL 必须被数据库拒绝");
        }
    }

    @Test
    @DisplayName("执行记录的 executed_sql 是 NOT NULL")
    void executedSqlIsRequired() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            assertThrows(SQLException.class, () -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_check_run
                              (check_id, ts, status, started_at, executed_sql)
                            VALUES (1, '2026-11-14 00:00:00', 'PASS', NOW(), NULL)""");
                }
            }, "没有实际执行的 SQL 就无法复现这次判定");
        }
    }

    @Test
    @DisplayName("value 用 DECIMAL：0.1+0.2 不带浮点误差")
    void valueIsDecimal() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            try (Statement st = c.createStatement()) {
                st.execute("""
                        INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                        VALUES (9, '2026-11-14 00:00:00', NOW(), 0.1, 1)""");
                st.execute("""
                        INSERT INTO gd_metric_point (check_id, ts, collected_at, value, run_id)
                        VALUES (10, '2026-11-14 00:00:00', NOW(), 0.2, 1)""");
            }
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("""
                         SELECT (SELECT value FROM gd_metric_point WHERE check_id=9)
                              + (SELECT value FROM gd_metric_point WHERE check_id=10) AS s""")) {
                rs.next();
                assertEquals("0.30000000", rs.getBigDecimal("s").toPlainString(),
                        "DOUBLE 会得到 0.30000000000000004");
            }
        }
    }

    @Test
    @DisplayName("忽略事件不填原因会被数据库拒绝")
    void ignoreRequiresReason() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            // 状态机已强校验，这里是库层的最后一道：防绕过服务层的写入
            assertThrows(SQLException.class, () -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_incident
                              (table_id, severity, status, from_ts, to_ts, anomaly_count, title)
                            VALUES (1, 'HIGH', 'IGNORED', NOW(), NOW(), 1, 'x')""");
                }
            }, "IGNORED 却没有 ignore_reason 必须被拒绝");

            assertDoesNotThrow(() -> {
                try (Statement st = c.createStatement()) {
                    st.execute("""
                            INSERT INTO gd_incident
                              (table_id, severity, status, from_ts, to_ts, anomaly_count, title,
                               ignore_reason)
                            VALUES (1, 'HIGH', 'IGNORED', NOW(), NOW(), 1, 'x', '计划内迁移')""");
                }
            });
        }
    }

    @Test
    @DisplayName("事件与异常的时间窗外键关系能查回来")
    void anomalyLinksToIncident() throws Exception {
        try (Connection c = connect()) {
            createAll(c);
            try (Statement st = c.createStatement()) {
                st.execute("""
                        INSERT INTO gd_incident (id, table_id, severity, status, from_ts, to_ts,
                                                 anomaly_count, title)
                        VALUES (7, 1, 'HIGH', 'OPEN', '2026-11-15 06:00:00',
                                '2026-11-15 06:20:00', 2, '订单表 行数异常')""");
                st.execute("""
                        INSERT INTO gd_anomaly (check_id, table_id, run_id, ts, detected_at,
                                                severity, kind, incident_id)
                        VALUES (100, 1, 1, '2026-11-15 06:00:00', NOW(), 'HIGH',
                                'ROW_COUNT_DROP', 7)""");
            }
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT COUNT(*) FROM gd_anomaly WHERE incident_id = 7")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    private static boolean tableExists(Connection c, String table) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM information_schema.tables "
                             + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'")) {
            rs.next();
            return rs.getInt(1) > 0;
        }
    }
}
