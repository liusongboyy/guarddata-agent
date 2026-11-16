package com.liusongboyy.guarddata.engine.profile;

import com.liusongboyy.guarddata.engine.datasource.DatasourceResolver;
import com.liusongboyy.guarddata.engine.datasource.SqlExecutor;
import com.liusongboyy.guarddata.engine.check.CheckSuggester;
import com.liusongboyy.guarddata.engine.check.SuggestedCheck;
import com.liusongboyy.guarddata.engine.datasource.dialect.MySqlDialect;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 画像：真库验证「一条 SQL 算全部列」。
 *
 * <p>为什么必须用真库：手写一个 fake executor 不解析 SQL，列序错了、
 * 别名撞了、{@code COUNT(DISTINCT)} 在 NULL 上的行为不同——这些都会让测试照绿，
 * 而真实数据上的画像结果是错的。
 *
 * <p>重点在三条边界：NULL 要去重计数里排除、{@code total_rows} 与
 * {@code null_count} 的比值、以及**画像结果必须能直接喂给建议检查推导**。
 */
@Testcontainers
@DisplayName("列画像（真库）")
class ColumnProfilerIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("guarddata_it")
            .withUsername("test")
            .withPassword("test");

    private static final String DS_ID = "ds-1";
    private static DatasourceResolver resolver;

    private static HikariDataSource pool;

    @BeforeAll
    static void setUp() {
        // 1.21.4 的 JdbcDatabaseContainer 没有 getDataSource()，自己建池。
        // 这也更贴近生产形态：真实路径也是 HikariCP
        pool = new HikariDataSource();
        pool.setJdbcUrl(MYSQL.getJdbcUrl());
        pool.setUsername(MYSQL.getUsername());
        pool.setPassword(MYSQL.getPassword());
        pool.setMaximumPoolSize(4);
        resolver = id -> pool;

        try (Connection c = pool.getConnection();
             Statement st = c.createStatement()) {
            st.execute("""
                    CREATE TABLE orders (
                      id       BIGINT       NOT NULL PRIMARY KEY,
                      dt       DATE         NOT NULL,
                      region   VARCHAR(20)  NULL,
                      status   VARCHAR(20)  NOT NULL,
                      amount   DECIMAL(12,2) NULL,
                      memo     TEXT         NULL
                    )""");
            // 10 行：region 三取值（含 2 个 NULL），status 两取值，amount 有 1 个 NULL
            st.execute("""
                    INSERT INTO orders (id, dt, region, status, amount, memo) VALUES
                    (1,'2026-11-01','华东','PAID',10.00,'a'),
                    (2,'2026-11-01','华东','PAID',20.00,NULL),
                    (3,'2026-11-01','华南','PAID',30.00,'c'),
                    (4,'2026-11-01','华北','REFUND',NULL,'d'),
                    (5,'2026-11-01',NULL  ,'PAID',50.00,'e'),
                    (6,'2026-11-02','华东','PAID',60.00,NULL),
                    (7,'2026-11-02','华南','REFUND',70.00,'g'),
                    (8,'2026-11-02',NULL  ,'PAID',80.00,'h'),
                    (9,'2026-11-02','华东','PAID',90.00,NULL),
                    (10,'2026-11-02','华北','PAID',100.00,'j')
                    """);
        } catch (Exception e) {
            throw new IllegalStateException("建表失败", e);
        }
    }

    private static ColumnProfiler profiler() {
        return new ColumnProfiler(new SqlExecutor(resolver), new MySqlDialect());
    }

    private static final java.time.LocalDate DAY = java.time.LocalDate.of(2026, 11, 1);

    /** 六列，顺序与 orders 表一致。 */
    private static List<ColumnProfiler.ColumnSpec> orderColumns() {
        return List.of(
                new ColumnProfiler.ColumnSpec("id", "bigint", false, true),
                new ColumnProfiler.ColumnSpec("dt", "date", false, false),
                new ColumnProfiler.ColumnSpec("region", "varchar(20)", true, false),
                new ColumnProfiler.ColumnSpec("status", "varchar(20)", false, false),
                new ColumnProfiler.ColumnSpec("amount", "decimal(12,2)", true, false),
                new ColumnProfiler.ColumnSpec("memo", "text", true, false));
    }

    private static Map<String, ColumnProfile> byName(List<ColumnProfile> cols) {
        return cols.stream().collect(java.util.stream.Collectors.toMap(
                ColumnProfile::column, c -> c));
    }

    @Test
    @DisplayName("一条 SQL 拿到所有列的去重数与空值数")
    void profilesAllColumnsInOneQuery() {
        List<ColumnProfile> cols = profiler().profile(DS_ID, null, "orders", null, null, orderColumns());
        Map<String, ColumnProfile> m = byName(cols);

        assertEquals(6, cols.size(), "六列都要有画像结果");

        // region: 3 个非空去重值（华东/华南/华北），2 个 NULL
        assertEquals(3L, m.get("region").distinctCount(), "COUNT(DISTINCT) 不把 NULL 算进去");
        assertEquals(2L, m.get("region").nullCount());
        assertEquals(10L, m.get("region").totalRows());

        // status: 2 个去重值，0 个 NULL
        assertEquals(2L, m.get("status").distinctCount());
        assertEquals(0L, m.get("status").nullCount());

        // amount: 9 个非空去重值（NULL 不算），1 个 NULL
        assertEquals(9L, m.get("amount").distinctCount());
        assertEquals(1L, m.get("amount").nullCount());

        // memo: text 列，3 个 NULL，7 个不同值
        assertEquals(7L, m.get("memo").distinctCount());
        assertEquals(3L, m.get("memo").nullCount());
    }

    @Test
    @DisplayName("画像结果直接能推出维度候选")
    void profileFeedsDimensionSuggester() {
        List<ColumnProfile> cols = profiler().profile(DS_ID, null, "orders", null, null, orderColumns());

        List<DimensionSuggester.Candidate> candidates = DimensionSuggester.rank(cols);
        List<String> names = candidates.stream().map(DimensionSuggester.Candidate::column).toList();

        assertTrue(names.contains("region"), "region 基数 3、去重率 30%，应是候选：" + names);
        assertTrue(names.contains("status"), "status 基数 2，应是候选：" + names);
        assertFalse(names.contains("id"), "主键不是候选");
        assertFalse(names.contains("memo"), "text 列不是候选");
        assertFalse(names.contains("amount"), "amount 基数 9 但去重率 90% > 50%，不是候选");
    }

    @Test
    @DisplayName("画像结果直接能推出建议检查")
    void profileFeedsCheckSuggester() {
        List<ColumnProfile> cols = profiler().profile(DS_ID, null, "orders", null, null, orderColumns());
        TableProfile table = new TableProfile("orders", "guarddata_it", cols, true, "dt");

        List<SuggestedCheck> checks = CheckSuggester.suggest(table);
        assertTrue(checks.size() >= 4, "出口标准 A1：至少 4 条，实际 " + checks.size());

        // region 可空 → 推空值率；status 基数 2 → 推枚举集
        assertTrue(checks.stream().anyMatch(c ->
                c.metricType() == com.liusongboyy.guarddata.engine.check.MetricType.NULL_RATE
                        && "region".equals(c.columnName())));
        assertTrue(checks.stream().anyMatch(c ->
                c.metricType() == com.liusongboyy.guarddata.engine.check.MetricType.ENUM_SET
                        && "status".equals(c.columnName())));
    }

    @Test
    @DisplayName("空表不炸：totalRows 为 0 时画像仍然成功")
    void emptyTableProfiles() {
        try (Connection c = pool.getConnection();
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE empty_t (id BIGINT PRIMARY KEY, region VARCHAR(20) NULL)");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        List<ColumnProfile> cols = profiler().profile(DS_ID, null, "empty_t", null, null, List.of(
                new ColumnProfiler.ColumnSpec("id", "bigint", false, true),
                new ColumnProfiler.ColumnSpec("region", "varchar(20)", true, false)));
        assertEquals(2, cols.size());
        for (ColumnProfile c : cols) {
            assertEquals(0L, c.distinctCount());
            assertEquals(0L, c.totalRows());
        }
    }

    @Test
    @DisplayName("表不存在时抛异常而不是返回空列表")
    void missingTableThrows() {
        // 返回空列表会让"表名拼错"表现为"这张表没有列"，
        // 而接入向导里那看起来像"一切正常"
        assertThrows(RuntimeException.class,
                () -> profiler().profile(DS_ID, null, "no_such_table", null, null,
                        List.of(new ColumnProfiler.ColumnSpec("id", "bigint", false, true))));
    }
}
