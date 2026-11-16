package com.liusongboyy.guarddata.engine.profile;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 维度候选识别。规则来自 ADR-0005「决定一」，四条判据一个都不能松。
 *
 * <p>这个类锁住的是一条产品判断：**自动选错维度的后果是"看起来正确的错误归因"**。
 * 把 {@code created_by}（基数 8，全是运维账号名）当维度，归因会输出
 * "张三贡献了 82% 的降幅"——一个技术痕迹被当成业务原因，比不给归因更糟。
 */
@DisplayName("维度候选识别")
class DimensionSuggesterTest {

    private static final long TOTAL = 100_000;

    private static ColumnProfile col(String name, long distinct, long nulls, String type) {
        return new ColumnProfile(name, type, true, false, distinct, nulls, TOTAL, List.of());
    }

    private static ColumnProfile col(String name, long distinct, long nulls, String type, boolean pk) {
        return new ColumnProfile(name, type, true, pk, distinct, nulls, TOTAL, List.of());
    }

    @Test
    void 基数一到五十才是候选() {
        // 基数 1 没有区分度；基数 > 50 时 Adtributor 会输出"所有元素变化都很小"
        assertFalse(DimensionSuggester.isCandidate(col("c1", 1, 0, "varchar(10)")), "基数 1 不是候选");
        assertTrue(DimensionSuggester.isCandidate(col("c2", 2, 0, "varchar(10)")), "基数 2 是下限");
        assertTrue(DimensionSuggester.isCandidate(col("c50", 50, 0, "varchar(10)")), "基数 50 是上限");
        assertFalse(DimensionSuggester.isCandidate(col("c51", 51, 0, "varchar(10)")), "基数 51 超上限");
    }

    @Test
    void 主键不是候选() {
        // 主键做维度的归因结果永远是"这一行变了"，无意义
        ColumnProfile pk = new ColumnProfile("order_id", "bigint", false, true,
                100_000L, 0L, TOTAL, List.of());
        assertFalse(DimensionSuggester.isCandidate(pk));
    }

    @Test
    void 去重率过半不是候选() {
        // 接近全唯一的列（订单号、用户 id）不是维度
        // 去重率 = 60000/100000 = 60% > 50%
        assertFalse(DimensionSuggester.isCandidate(col("user_id", 60_000, 0, "bigint")),
                "去重率 60% 应被排除");
        // 去重率 = 40000/100000 = 40% < 50%，但基数 40000 > 50 也会被基数判据挡下
        assertFalse(DimensionSuggester.isCandidate(col("mid", 40_000, 0, "bigint")));
        // 只有两条判据都过才是候选
        assertTrue(DimensionSuggester.isCandidate(col("region", 8, 0, "varchar(20)")));
    }

    @Test
    void 大对象类型不是候选() {
        // 不能 GROUP BY，且基数不可估
        for (String type : List.of("text", "longtext", "blob", "json", "mediumtext", "clob")) {
            assertFalse(DimensionSuggester.isCandidate(col("x", 10, 0, type)),
                    "类型 " + type + " 不该是维度候选");
        }
    }

    @Test
    void 未画像的列不是候选() {
        // distinctCount 为 NULL 表示还没画像。此时不能猜——
        // 猜"是候选"会让向导里出现一堆没依据的勾选项
        ColumnProfile unprofiled = new ColumnProfile("region", "varchar(20)", true, false,
                null, null, null, List.of());
        assertFalse(DimensionSuggester.isCandidate(unprofiled));
    }

    @Test
    void 排名的三档优先级() {
        List<ColumnProfile> cols = List.of(
                // 基数 120：超上限，本就非候选
                col("product_id", 120, 0, "bigint"),
                // 基数 45（不在 5-20 甜区）、列名不命中业务词
                col("code_a", 45, 0, "varchar(20)"),
                // 基数 12（甜区）、列名不命中
                col("level_x", 12, 0, "varchar(20)"),
                // 基数 6（甜区）、列名命中业务词 → 应该排第一
                col("region", 6, 0, "varchar(20)"),
                // 基数 40（非甜区）但列名命中业务词 → 排在甜区之后
                col("channel_name", 40, 0, "varchar(20)")
        );

        List<DimensionSuggester.Candidate> ranked = DimensionSuggester.rank(cols);

        assertEquals(4, ranked.size(), "product_id 基数 120 应被排除");
        assertEquals("region", ranked.get(0).column(), "甜区 + 业务词 → 第一");
        // 甜区（level_x, 12）优先于非甜区（channel_name, 40）
        assertEquals("level_x", ranked.get(1).column());
        assertEquals("channel_name", ranked.get(2).column());
        assertEquals("code_a", ranked.get(3).column());

        // rank 从 1 开始，连续
        for (int i = 0; i < ranked.size(); i++) {
            assertEquals(i + 1, ranked.get(i).rank());
        }
    }

    @Test
    void 排名理由要能展示给用户() {
        // 向导上要说清每个候选为什么被选（issue 02 的出口标准）
        List<DimensionSuggester.Candidate> ranked = DimensionSuggester.rank(
                List.of(col("region", 8, 0, "varchar(20)")));
        String reason = ranked.get(0).reason();
        assertTrue(reason.contains("8"), "要给出基数：" + reason);
        assertTrue(reason.contains("%"), "要给出占比：" + reason);
    }

    @Test
    void 默认勾选前六个() {
        // ADR-0005：rank ≤ 6 的默认勾选，其余可见但不勾
        List<ColumnProfile> many = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            many.add(col("dim" + i, 5 + i, 0, "varchar(20)"));
        }
        List<DimensionSuggester.Candidate> ranked = DimensionSuggester.rank(many);
        assertEquals(10, ranked.size());
        long selected = ranked.stream().filter(DimensionSuggester.Candidate::defaultSelected).count();
        assertEquals(6, selected, "默认勾选 6 个");
        assertTrue(ranked.get(5).defaultSelected());
        assertFalse(ranked.get(6).defaultSelected());
    }

    @Test
    void 空输入返回空而不是抛异常() {
        // 画像失败时会走到这里，不能因此炸掉接入向导
        assertTrue(DimensionSuggester.rank(List.of()).isEmpty());
        assertTrue(DimensionSuggester.rank(null).isEmpty());
    }
}
