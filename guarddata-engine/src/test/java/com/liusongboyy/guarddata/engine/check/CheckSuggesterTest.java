package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.profile.ColumnProfile;
import com.liusongboyy.guarddata.engine.profile.TableProfile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 建议检查推导。
 *
 * <p>issue 02 的出口标准 A1：「自动生成 ≥4 条建议检查」。这个类锁住的是
 * **哪些检查该推、哪些不该推**——推多了就是"规则配置地狱"的第一步
 * （feasibility：2000 条规则、80% 没人看、告警群被静音）。
 */
@DisplayName("建议检查推导")
class CheckSuggesterTest {

    private static final long TOTAL = 100_000;

    private static ColumnProfile col(String name, boolean nullable, long distinct,
                                     long nulls, String type, boolean primary) {
        return new ColumnProfile(name, type, nullable, primary, distinct, nulls, TOTAL, List.of());
    }

    private static TableProfile table(List<ColumnProfile> cols, boolean hasTimeColumn) {
        return new TableProfile("order_table", "orders", cols, hasTimeColumn, "dt");
    }

    @Test
    void 每张表都推行数检查() {
        List<SuggestedCheck> checks = CheckSuggester.suggest(
                table(List.of(col("id", false, 1000, 0, "bigint", true)), true));
        assertTrue(checks.stream().anyMatch(c -> c.metricType() == MetricType.ROW_COUNT),
                "行数是每张表都成立的基础检查");
    }

    @Test
    @DisplayName("★ 延迟检查必须带固定上限 2 天（兜住断数）")
    void freshnessHasFixedUpperBound() {
        // 冷启动期没有历史点，只靠动态基线的话断数会静默。
        // 实测：某表断数两天、延迟 172800 秒，界面只显示「基线积累中」
        SuggestedCheck fresh = CheckSuggester.suggest(
                        table(List.of(col("id", false, 1000, 0, "bigint", true)), true))
                .stream().filter(c -> c.metricType() == MetricType.FRESHNESS)
                .findFirst().orElseThrow();

        assertEquals(2 * DetectionSpec.SECONDS_PER_DAY, fresh.detection().fixedUpper(),
                "上限该是 2 天：日更表正常贴着 1 天，2 天意味着至少一整个分区没产出");
        assertNull(fresh.detection().fixedLower(), "延迟没有下限：负数由 SQL 的 < targetDay 过滤挡掉");
    }

    @Test
    @DisplayName("★ 行数检查必须带固定下限 1（兜住空分区）")
    void rowCountHasFixedLowerBound() {
        // 没有下限时，连续断数的第二天会因「上期为 0、变化率无定义」而静默。
        // 下限 1 让空分区在任何阶段（含冷启动）都直接判异常
        SuggestedCheck row = CheckSuggester.suggest(
                        table(List.of(col("id", false, 1000, 0, "bigint", true)), true))
                .stream().filter(c -> c.metricType() == MetricType.ROW_COUNT)
                .findFirst().orElseThrow();

        assertEquals(1.0, row.detection().fixedLower(),
                "下限必须是 1——判定用严格小于，写 0 时 0<0 为假会漏掉空分区");
        assertNull(row.detection().fixedUpper(), "行数不该有上限：大表不设限");
    }

    @Test
    void 有时间列才推数据延迟检查() {
        // 没有时间列就算不出延迟，推了也跑不了
        List<SuggestedCheck> withTime = CheckSuggester.suggest(
                table(List.of(col("id", false, 1000, 0, "bigint", true)), true));
        assertTrue(withTime.stream().anyMatch(c -> c.metricType() == MetricType.FRESHNESS));

        List<SuggestedCheck> noTime = CheckSuggester.suggest(
                table(List.of(col("id", false, 1000, 0, "bigint", true)), false));
        assertFalse(noTime.stream().anyMatch(c -> c.metricType() == MetricType.FRESHNESS),
                "无时间列时不推延迟检查");
    }

    @Test
    void 只给可空列推空值率() {
        // 空值率对 NOT NULL 列恒为 0，推它等于制造一条永远 PASS 的检查
        List<ColumnProfile> cols = List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("region", true, 8, 100, "varchar(20)", false),
                col("memo", false, 500, 0, "varchar(200)", false));
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(cols, true));

        List<String> nullRateCols = checks.stream()
                .filter(c -> c.metricType() == MetricType.NULL_RATE)
                .map(SuggestedCheck::columnName)
                .toList();
        assertEquals(List.of("region"), nullRateCols,
                "只有可空列才推空值率。实际：" + nullRateCols);
    }

    @Test
    void 主键与非高基数列不推唯一值数() {
        // 唯一值数对主键恒等于行数，与行数检查重复；
        // 对高基数列则每天大幅波动，是噪音源
        List<ColumnProfile> cols = List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("order_no", false, 100_000, 0, "varchar(32)", false),
                col("region", true, 8, 0, "varchar(20)", false));
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(cols, true));

        List<String> distinctCols = checks.stream()
                .filter(c -> c.metricType() == MetricType.DISTINCT_COUNT)
                .map(SuggestedCheck::columnName)
                .toList();
        assertTrue(distinctCols.contains("order_no"),
                "高基数列（去重率 100%）值得监控基数漂移：" + distinctCols);
        assertFalse(distinctCols.contains("region"),
                "低基数列的唯一值数稳定，监控它价值低：" + distinctCols);
        assertFalse(distinctCols.contains("id"), "主键与行数重复：" + distinctCols);
    }

    @Test
    void 低基数列推枚举值集合检查() {
        // 基数 ≤ 20 的列，新出现的取值往往就是问题（新增了一个状态码）
        List<ColumnProfile> cols = List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("status", false, 6, 0, "varchar(20)", false),
                col("region", true, 40, 0, "varchar(20)", false));
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(cols, true));

        List<String> enumCols = checks.stream()
                .filter(c -> c.metricType() == MetricType.ENUM_SET)
                .map(SuggestedCheck::columnName)
                .toList();
        assertEquals(List.of("status"), enumCols, "只有基数 ≤ 20 的列推枚举集：" + enumCols);
    }

    @Test
    void 每张表都推结构变更检查() {
        List<SuggestedCheck> checks = CheckSuggester.suggest(
                table(List.of(col("id", false, 1000, 0, "bigint", true)), true));
        assertTrue(checks.stream().anyMatch(c -> c.metricType() == MetricType.SCHEMA_CHANGE),
                "结构变更检测成本近 0，且是归因 L4 唯一的确定性输入");
    }

    @Test
    void 典型订单表至少推四条() {
        // 出口标准 A1
        List<ColumnProfile> cols = List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("dt", false, 30, 0, "date", false),
                col("region", true, 8, 50, "varchar(20)", false),
                col("status", false, 6, 0, "varchar(20)", false),
                col("amount", true, 900, 100, "decimal(12,2)", false));
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(cols, true));

        assertTrue(checks.size() >= 4, "应至少 4 条，实际 " + checks.size());
        // 去重：同一个 (metricType, columnName) 不能出现两次
        long distinctKeys = checks.stream()
                .map(c -> c.metricType() + "/" + c.columnName())
                .distinct().count();
        assertEquals(checks.size(), distinctKeys, "建议检查不能重复");
    }

    @Test
    void 每条建议都带口径说明() {
        // caliber 在 gd_check 里是 NOT NULL：产品与问数各自建模，
        // 口径分叉必须可见而不是静默
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("region", true, 8, 0, "varchar(20)", false)), true));
        for (SuggestedCheck c : checks) {
            assertNotNull(c.caliber(), c.name() + " 缺口径");
            assertFalse(c.caliber().isBlank(), c.name() + " 的口径是空的");
        }
    }

    @Test
    void 每条建议都带初始判定方式() {
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(List.of(
                col("id", false, 1000, 0, "bigint", true)), true));
        for (SuggestedCheck c : checks) {
            assertNotNull(c.detection(), c.name() + " 缺判定配置");
        }
        // 结构变更没有"数值基线"，它只看有没有变化
        SuggestedCheck schema = checks.stream()
                .filter(c -> c.metricType() == MetricType.SCHEMA_CHANGE)
                .findFirst().orElseThrow();
        assertEquals(com.liusongboyy.guarddata.engine.detect.DetectionSpec.defaults()
                        .zThresholdFull() > 0, true);
        assertNotNull(schema.detection());
    }

    @Test
    void 大对象列不推空值率而是跳过() {
        // text/blob 的空值率要扫全表且没太大意义（大字段很少为空）
        List<ColumnProfile> cols = List.of(
                col("id", false, 1000, 0, "bigint", true),
                col("content", true, 900, 10, "longtext", false));
        List<SuggestedCheck> checks = CheckSuggester.suggest(table(cols, true));
        assertTrue(checks.stream()
                        .filter(c -> c.metricType() == MetricType.NULL_RATE)
                        .noneMatch(c -> "content".equals(c.columnName())),
                "大对象列不推空值率");
    }

    @Test
    void 空列清单只推表级检查() {
        List<SuggestedCheck> checks = CheckSuggester.suggest(
                new TableProfile("t", null, List.of(), false, null));
        assertTrue(checks.stream().anyMatch(c -> c.metricType() == MetricType.ROW_COUNT));
        assertTrue(checks.stream().anyMatch(c -> c.metricType() == MetricType.SCHEMA_CHANGE));
        assertTrue(checks.stream().allMatch(c -> c.columnName() == null),
                "没有列时不该出现列级检查");
    }
}
