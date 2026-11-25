package com.liusongboyy.guarddata.engine.attribution;

import com.liusongboyy.guarddata.engine.attribution.CrossDrill.Input;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L3 交叉下钻。
 *
 * <p>两个最容易错的地方：样本太少仍硬拆（结论被噪声主导）、
 * 子切片占比没变却报成"这个切片有问题"（下一步动作完全不同）。
 */
@DisplayName("交叉下钻")
class CrossDrillTest {

    private static Input input(Map<String, Double> base, Map<String, Double> current,
                               double parentBaseRows) {
        return new Input("region_code", List.of("华东"), "channel_code",
                base, current, parentBaseRows);
    }

    @Test
    @DisplayName("★ 切片内某子项占主导 → 报出它，并给出占比变化")
    void findsDominantSlice() {
        // 华东内部：直营从 8500 掉到 1200，其余基本不变
        var r = CrossDrill.drill(input(
                Map.of("直营", 8500.0, "代理", 500.0, "在线", 1000.0),
                Map.of("直营", 1200.0, "代理", 480.0, "在线", 950.0),
                10_000));

        assertTrue(r.hasFinding());
        assertEquals("直营", r.slice());
        assertTrue(r.coverage() > 0.5, "解释力 " + r.coverage());
        var f = r.findings().get(0);
        assertEquals(Finding.Layer.L3, f.layer());
        assertTrue(f.statement().contains("直营"), f.statement());
    }

    @Test
    @DisplayName("★ 子切片在父切片内占比几乎没变 → 明说「整体等比例缩小」")
    void warnsWhenShareUnchanged() {
        // 直营在华东内一直是 85%，两期等比下降——不是直营本身的问题
        var r = CrossDrill.drill(input(
                Map.of("直营", 8500.0, "代理", 1500.0),
                Map.of("直营", 2550.0, "代理", 450.0),
                10_000));

        assertTrue(r.hasFinding());
        var ev = r.findings().get(0).evidence();
        boolean warned = ev.values().stream()
                .anyMatch(v -> String.valueOf(v).contains("等比例缩小"));
        assertTrue(warned, "占比没变时必须提示，否则会误导：" + ev);
    }

    @Test
    @DisplayName("★ 切片内样本太少 → 不拆，并说清原因")
    void skipsWhenSampleTooSmall() {
        var r = CrossDrill.drill(input(
                Map.of("直营", 80.0, "代理", 20.0),
                Map.of("直营", 10.0, "代理", 18.0),
                100));   // 低于 MIN_SLICE_ROWS

        assertFalse(r.hasFinding());
        assertNotNull(r.skipReason());
        assertTrue(r.skipReason().contains("样本太少"), r.skipReason());
    }

    @Test
    @DisplayName("切片内分散 → 是有效结论，不是跳过")
    void dispersedIsAConclusion() {
        var r = CrossDrill.drill(input(
                Map.of("a", 2500.0, "b", 2500.0, "c", 2500.0, "d", 2500.0),
                Map.of("a", 1250.0, "b", 1250.0, "c", 1250.0, "d", 1250.0),
                10_000));

        assertTrue(r.dispersed(), "实际：" + r);
        assertTrue(r.hasFinding(), "分散也要有 finding，让界面能显示");
        assertNull(r.skipReason(), "分散不是跳过");
        assertTrue(r.findings().get(0).statement().contains("分散"));
    }

    @Test
    @DisplayName("父维度与子维度相同 → 不拆")
    void sameDimension() {
        var r = CrossDrill.drill(new Input("region_code", List.of("华东"), "region_code",
                Map.of("a", 100.0), Map.of("a", 50.0), 10_000));
        assertNotNull(r.skipReason());
    }

    @Test
    @DisplayName("上游没选出具体切片 → 不拆")
    void noParentValue() {
        var r = CrossDrill.drill(new Input("region_code", List.of(), "channel_code",
                Map.of("a", 100.0), Map.of("a", 50.0), 10_000));
        assertNotNull(r.skipReason());
    }

    @Test
    @DisplayName("挑子维度：优先基数小的，且排除父维度")
    void pickChild() {
        var dims = List.of(
                new AttributionPlan.DimensionRef("region_code", 4),
                new AttributionPlan.DimensionRef("channel_code", 4),
                new AttributionPlan.DimensionRef("member_level", 4),
                new AttributionPlan.DimensionRef("store", 40));

        var picked = CrossDrill.pickChild("region_code", dims);
        assertTrue(picked.isPresent());
        assertNotEquals("region_code", picked.get().column());
        assertTrue(picked.get().cardinality() <= 4,
                "应优先基数小的：" + picked.get());
    }
}
