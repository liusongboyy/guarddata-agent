package com.liusongboyy.guarddata.service.check;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 检查执行时"查哪个索引"。
 *
 * <p>这是 ES 支持里最容易出不报错的错的一环：索引名算错 →
 * 查一个不存在的索引 → <b>返回 0 行，不报错</b>。
 * 而"检查返回 0 行"在数据质量产品里看起来完全像"数据没了"。
 */
@DisplayName("表名/索引名解析")
class TableNameResolveTest {

    private static final LocalDate DAY = LocalDate.of(2025, 8, 1);

    private static TableRow table(String name, String kind, String template, String format) {
        return new TableRow(1, 1, "演示库", "MYSQL5.7", null, name, null, null, "dt", "RANGE",
                false, null, null, true, 0, kind, template, format);
    }

    @Test
    void 关系库直接用物理表名() {
        assertEquals("orders", CheckRunService.resolveTableName(
                table("orders", null, null, null), DAY));
    }

    @Test
    void ES通配符原样使用() {
        // 通配符优先：ES 按索引名里的日期做索引级裁剪，
        // 而且**不怕日期算错**——这是它比"按日期展开"更可靠的原因
        assertEquals("sk_traffic_pos_day_*", CheckRunService.resolveTableName(
                table("sk_traffic_pos_day_20250801",
                        "WILDCARD", "sk_traffic_pos_day_*", null), DAY));
    }

    @Test
    void ES按日期展开() {
        assertEquals("sk_traffic_pos_day_20250801", CheckRunService.resolveTableName(
                table("sk_traffic_pos_day_20250801",
                        "DATED", "sk_traffic_pos_day_{date}", "yyyyMMdd"), DAY));
    }

    @Test
    void ES按周展开用ISO周() {
        // 2025-05-12 是 2025 年第 20 周
        assertEquals("sk_traffic_kfk_pos_week_202520", CheckRunService.resolveTableName(
                table("sk_traffic_kfk_pos_week_202520",
                        "DATED", "sk_traffic_kfk_pos_week_{date}", "yyyyww"),
                LocalDate.of(2025, 5, 12)));
    }

    @Test
    void 跨年周算对() {
        // 2025-12-29 属于 2026 年第 1 周。算成 202501 就是一个不存在的索引
        assertEquals("sk_traffic_kfk_pos_week_202601", CheckRunService.resolveTableName(
                table("sk_traffic_kfk_pos_week_202520",
                        "DATED", "sk_traffic_kfk_pos_week_{date}", "yyyyww"),
                LocalDate.of(2025, 12, 29)));
    }

    @Test
    void 模式配错时抛异常而不是回落到物理表名() {
        // **这条最要紧。** 回落到物理表名会查一个叫
        // "sk_traffic_pos_day_20250801" 的索引——它恰好存在，
        // 于是检查一直只看那一天，而没人发现。
        // 或者更糟：通配符写错时查一个不存在的索引，返回 0 行。
        assertThrows(IllegalArgumentException.class,
                () -> CheckRunService.resolveTableName(
                        table("sk_traffic_pos_day_20250801", "DATED",
                                "sk_traffic_pos_day_{date}", null), DAY));
        assertThrows(IllegalArgumentException.class,
                () -> CheckRunService.resolveTableName(
                        table("x", "WILDCARD", "x_no_star", null), DAY));
    }
}
