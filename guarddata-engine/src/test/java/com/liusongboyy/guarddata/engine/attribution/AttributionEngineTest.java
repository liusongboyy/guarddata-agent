package com.liusongboyy.guarddata.engine.attribution;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 归因编排：L1 → L2，四状态（验收 A3 / A4 / A5）。
 */
@DisplayName("归因编排")
class AttributionEngineTest {

    private static Map<String, Double> dist(Object... kv) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], ((Number) kv[i + 1]).doubleValue());
        }
        return m;
    }

    private static AttributionPlan plan(double deviation, List<AttributionPlan.L1Signal> l1,
                                        List<AttributionPlan.DimensionRef> dims) {
        return new AttributionPlan(
                new AttributionPlan.AnomalyRef("METRIC_DEVIATION", "EXPRESSION", null, deviation),
                dims, l1, 5, 2);
    }

    private static AttributionPlan.DimensionRef dim(String name, long card) {
        return new AttributionPlan.DimensionRef(name, card);
    }

    private static AttributionPlan.DimensionSlices slices(String dim,
                                                          Map<String, Double> base,
                                                          Map<String, Double> curr) {
        return new AttributionPlan.DimensionSlices(dim, base, curr);
    }

    @Nested
    @DisplayName("A2/A4：L1 判断数据没进来")
    class L1DataMissing {

        @Test
        void 行数与当前指标同幅下跌时结论是数据没进来且不再下钻() {
            // 金额跌 38%、行数也跌 38% → 不是区域问题，是数据没进来
            AttributionPlan p = plan(-0.38,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.38, true)),
                    List.of(dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region", dist("华东", 500, "华南", 500),
                            dist("华东", 310, "华南", 310))));

            assertEquals(AttributionStatus.COMPLETE, r.status());
            assertTrue(r.findings().get(0).statement().contains("数据没有进来"),
                    r.findings().get(0).statement());
            // 不应有 L2 finding：下钻会给出"华东解释了 80%"的误导结论
            assertTrue(r.findings().stream().noneMatch(f -> f.layer() == Finding.Layer.L2),
                    "L1 已确定时不该继续下钻");
            assertEquals(0, r.dimensionsTried());
        }

        @Test
        void 行数正常时排除数据没进来并继续下钻() {
            AttributionPlan p = plan(-0.38,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.02, false)),
                    List.of(dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region", dist("华东", 500, "华南", 300, "华北", 200),
                            dist("华东", 190, "华南", 280, "华北", 150))));

            assertEquals(AttributionStatus.COMPLETE, r.status());
            assertTrue(r.findings().stream()
                            .anyMatch(f -> f.statement().contains("表行数正常")),
                    "应有排除数据没进来的说明");
            assertTrue(r.findings().stream().anyMatch(f -> f.layer() == Finding.Layer.L2),
                    "应继续做维度下钻");
        }

        @Test
        void 行数跌幅与当前差别大时不算数据没进来() {
            // 行数只跌 5%、金额跌 38% → 行不是主因
            AttributionPlan p = plan(-0.38,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.05, true)),
                    List.of(dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region", dist("华东", 800, "华南", 200),
                            dist("华东", 760, "华南", 190))));

            assertTrue(r.findings().stream()
                            .noneMatch(f -> f.statement().contains("数据没有进来")),
                    "幅度差 33 个百分点，不能判为数据没进来");
        }
    }

    @Nested
    @DisplayName("A4：维度下钻找到华东")
    class L2Attribution {

        @Test
        void 华东EP八成时给出该结论与证据() {
            AttributionPlan p = plan(-0.38,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.02, false)),
                    List.of(dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region", dist("华东", 500, "华南", 300, "华北", 200),
                            dist("华东", 190, "华南", 280, "华北", 150))));

            Finding l2 = r.findings().stream()
                    .filter(f -> f.layer() == Finding.Layer.L2).findFirst().orElseThrow();

            assertTrue(l2.statement().contains("华东"), l2.statement());
            // 证据必须带数字，用户可以拿计算器验
            assertEquals("-310", l2.evidence().get("变化"));
            assertEquals("500", l2.evidence().get("基期"));
            assertEquals("190", l2.evidence().get("本期"));
            assertTrue(l2.evidence().containsKey("EP"));
            assertTrue(l2.evidence().containsKey("surprise"));
        }
    }

    @Nested
    @DisplayName("A5：降幅分散时不编原因")
    class L2Dispersed {

        @Test
        void 各维度贡献都小的时候明说分散() {
            AttributionPlan p = plan(-0.15,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.01, false)),
                    List.of(dim("region", 5)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region",
                            dist("A", 100, "B", 100, "C", 100, "D", 100, "E", 100),
                            dist("A", 85, "B", 85, "C", 85, "D", 85, "E", 85))));

            Finding l2 = r.findings().stream()
                    .filter(f -> f.layer() == Finding.Layer.L2).findFirst().orElseThrow();

            assertTrue(l2.statement().contains("分散"), l2.statement());
            // **不许编一个具体原因**
            assertFalse(l2.statement().contains("华东") || l2.statement().contains("贡献"),
                    "分散时必须明说，不能硬挑一个：" + l2.statement());
        }
    }

    @Nested
    @DisplayName("NOT_APPLICABLE 与 FAILED 必须分开")
    class StatusSemantics {

        @Test
        void 无维度且无L1结论时是NOT_APPLICABLE而不是FAILED() {
            AttributionPlan p = plan(-0.5, List.of(), List.of());

            AttributionResult r = AttributionEngine.attribute(p, List.of());

            assertEquals(AttributionStatus.NOT_APPLICABLE, r.status(),
                    "无维度可下钻是'不适用'，不是'坏了'");
            assertTrue(r.stopReason().contains("维度"), r.stopReason());
        }

        @Test
        void 基数超过五十的维度不自动下钻() {
            AttributionPlan p = plan(-0.5, List.of(), List.of(dim("user_id", 100_000), dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("region", dist("A", 100), dist("A", 10))));

            assertEquals(1, r.dimensionsTried(), "只该下钻 region");
        }

        @Test
        void 维度预算耗尽时返回PARTIAL且保留已有findings() {
            AttributionPlan p = new AttributionPlan(
                    new AttributionPlan.AnomalyRef("METRIC_DEVIATION", "EXPRESSION", null, -0.4),
                    List.of(dim("d1", 5), dim("d2", 5), dim("d3", 5), dim("d4", 5),
                            dim("d5", 5), dim("d6", 5)),
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, 0.0, false)),
                    2, 2);

            AttributionResult r = AttributionEngine.attribute(p,
                    List.of(slices("d1", dist("A", 100), dist("A", 10)),
                            slices("d2", dist("A", 100), dist("A", 10))));

            assertEquals(AttributionStatus.PARTIAL, r.status());
            assertNotNull(r.stopReason());
            assertTrue(r.hasFindings(), "部分完成也要展示已有结论");
            assertEquals(2, r.dimensionsTried());
        }

        @Test
        void 归因输入为空是FAILED() {
            assertEquals(AttributionStatus.FAILED,
                    AttributionEngine.attribute(null, null).status());
        }
    }

    @Nested
    @DisplayName("L1 信号：空值率与延迟")
    class L1Signals {

        @Test
        void 当前列自身空值率突增时直接指向该列() {
            AttributionPlan p = new AttributionPlan(
                    new AttributionPlan.AnomalyRef("NULL_RATE_SPIKE", "NULL_RATE", "region", 0.3),
                    List.of(),
                    List.of(new AttributionPlan.L1Signal("NULL_RATE", "region", 0.3, true),
                            new AttributionPlan.L1Signal("ROW_COUNT", null, 0.0, false)),
                    5, 2);

            AttributionResult r = AttributionEngine.attribute(p, List.of());

            assertTrue(r.findings().stream()
                            .anyMatch(f -> f.statement().contains("该列自身的空值率突增")),
                    "应直接指向 region 列");
            assertEquals(AttributionStatus.NOT_APPLICABLE, r.status(),
                    "列级空值率异常不需要维度下钻");
        }

        @Test
        void 延迟也异常时提示可能只是数据没到齐() {
            AttributionPlan p = plan(-0.4,
                    List.of(new AttributionPlan.L1Signal("ROW_COUNT", null, -0.4, true),
                            new AttributionPlan.L1Signal("FRESHNESS", "dt", 5.0, true)),
                    List.of(dim("region", 8)));

            AttributionResult r = AttributionEngine.attribute(p, List.of());

            // 行数同幅 → 数据没进来，那条优先
            assertTrue(r.findings().stream()
                    .anyMatch(f -> f.statement().contains("数据没有进来")));
        }
    }

    @Nested
    @DisplayName("顶层 finding 的取法")
    class TopFindings {

        @Test
        void L1优先于L2进卡片() {
            AttributionResult r = new AttributionResult(AttributionStatus.COMPLETE,
                    List.of(Finding.of(Finding.Layer.L2, "维度结论", "sql"),
                            Finding.of(Finding.Layer.L1, "数据层结论", "run")),
                    null, 1);

            List<Finding> top = r.topFindings(1);
            assertEquals(Finding.Layer.L1, top.get(0).layer(),
                    "L1 回答'是不是数据没进来'，最该先展示");
        }
    }
}
