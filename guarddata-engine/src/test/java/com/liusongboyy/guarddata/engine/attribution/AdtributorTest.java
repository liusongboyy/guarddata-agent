package com.liusongboyy.guarddata.engine.attribution;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Adtributor 单维度归因（feasibility §3.1 / 验收 A4 / A5）。
 *
 * <h2>两个指标回答两个不同的问题</h2>
 *
 * <ul>
 *   <li><b>EP</b>（explanation power）= 该取值的变化 / 总变化 —— "它解释了多少"</li>
 *   <li><b>surprise</b> = 基期占比与本期占比的 JS 散度 —— "这个维度是不是问题所在地"</li>
 * </ul>
 *
 * <p>两者都需要：EP 高但 surprise 低，说明只是自然波动被放大。
 * 只用 EP 会把"本来就占 80% 的大区正常波动"排第一。
 */
@DisplayName("Adtributor")
class AdtributorTest {

    private static Map<String, Double> dist(Object... kv) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], ((Number) kv[i + 1]).doubleValue());
        }
        return m;
    }

    @Nested
    @DisplayName("EP：解释力")
    class ExplanationPower {

        @Test
        void 验收A4_华东贡献八成降幅() {
            // 基期 1000 → 本期 620，总降 380。
            // 华东：500 → 190，降 310 → EP = 310/380 = 0.816
            Map<String, Double> base = dist("华东", 500, "华南", 300, "华北", 200);
            Map<String, Double> curr = dist("华东", 190, "华南", 280, "华北", 150);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);

            assertEquals("华东", ranked.get(0).value());
            assertEquals(310.0 / 380.0, ranked.get(0).explanationPower(), 1e-9,
                    "华东应解释 81.6% 的降幅");
            assertTrue(ranked.get(0).explanationPower() > 0.67,
                    "应超过 67% 的阈值：" + ranked.get(0).explanationPower());
        }

        @Test
        void EP按绝对值排序最负的变化排前() {
            // 降幅场景：变化最负的排第一
            Map<String, Double> base = dist("A", 100, "B", 100, "C", 100);
            Map<String, Double> curr = dist("A", 90, "B", 10, "C", 100);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);

            assertEquals("B", ranked.get(0).value(), "B 降了 90，是主要贡献者");
            // 总降 100（B 降 90 + A 降 10），B 的 EP = 90/100
            assertEquals(0.9, ranked.get(0).explanationPower(), 1e-9,
                    "B 解释了 90% 的降幅");
        }

        @Test
        void 新增取值也算贡献() {
            // 基期没有"跨境"，本期占 200 —— 这是新增渠道带来的增长
            Map<String, Double> base = dist("线上", 500, "线下", 500);
            Map<String, Double> curr = dist("线上", 500, "线下", 500, "跨境", 200);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);

            assertEquals("跨境", ranked.get(0).value());
            assertEquals(1.0, ranked.get(0).explanationPower(), 1e-9,
                    "它解释了全部增长");
        }

        @Test
        void 消失的取值贡献为满() {
            Map<String, Double> base = dist("线上", 500, "线下", 500);
            Map<String, Double> curr = dist("线上", 500);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);

            assertEquals("线下", ranked.get(0).value());
            assertEquals(1.0, ranked.get(0).explanationPower(), 1e-9);
        }
    }

    @Nested
    @DisplayName("surprise：占比变化的意外程度")
    class Surprise {

        @Test
        void 大区的正常波动surprise低() {
            // 华东占八成，降 5%：EP 高（因为基数大）但 surprise 低
            Map<String, Double> base = dist("华东", 800, "华南", 200);
            Map<String, Double> curr = dist("华东", 760, "华南", 190);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);

            // 占比：华东 80% → 80%，几乎没变
            assertEquals(0.0, ranked.get(0).surprise(), 0.01,
                    "华东占比基本没变，surprise 应接近 0：" + ranked.get(0).surprise());
        }

        @Test
        void 小区占比剧变时surprise高() {
            // 华南从 5% 涨到 40%：绝对量小但结构变了
            Map<String, Double> base = dist("华东", 950, "华南", 50);
            Map<String, Double> curr = dist("华东", 600, "华南", 400);

            List<AttributedValue> bySurprise = Adtributor.rank(base, curr, 0.67);
            AttributedValue south = bySurprise.stream()
                    .filter(a -> "华南".equals(a.value())).findFirst().orElseThrow();

            // pointwise JSD 贡献：½·(0.05·log₂(0.05/0.225) + 0.40·log₂(0.40/0.225))
            // ≈ 0.1118。这个值可以手算验证
            assertEquals(0.1118, south.surprise(), 0.001,
                    "该取值对整体 JSD 的贡献：" + south.surprise());
            // 相比之下华东的占比几乎没变
            AttributedValue east = bySurprise.stream()
                    .filter(a -> "华东".equals(a.value())).findFirst().orElseThrow();
            // 华南的贡献约为华东的 3.9 倍——这是"谁在变"这个问题的答案
            assertTrue(south.surprise() > east.surprise() * 3,
                    "华南的 surprise 应显著高于华东：" + south.surprise()
                            + " vs " + east.surprise());
        }

        @Test
        void surprise是JS散度且对称有界() {
            // JS 散度 ∈ [0, log2] ≈ [0, 1]（以 2 为底）
            Map<String, Double> base = dist("A", 100);
            Map<String, Double> curr = dist("A", 100);
            assertEquals(0.0, Adtributor.jsDivergence(base, curr), 1e-9,
                    "相同分布散度为 0");

            Map<String, Double> p = dist("A", 100);
            Map<String, Double> q = dist("B", 100);
            double js = Adtributor.jsDivergence(p, q);
            assertEquals(1.0, js, 1e-9, "完全不重叠的分布散度为 1（以 2 为底）");
            // 对称
            assertEquals(js, Adtributor.jsDivergence(q, p), 1e-9);
        }
    }

    @Nested
    @DisplayName("阈值与选择")
    class Threshold {

        @Test
        void 只解释百分之七十时未达阈值() {
            Map<String, Double> base = dist("A", 100, "B", 100, "C", 100, "D", 100);
            Map<String, Double> curr = dist("A", 30, "B", 30, "C", 70, "D", 70);

            Selection sel = Adtributor.select(base, curr, 0.67);

            // 总降 200；A 降 70（35%）、B 降 70（35%）→ A+B = 70% < 67%? 不，70% > 67%
            // 实际 A+B = 140/200 = 70% ≥ 67%，所以两个就够
            assertEquals(2, sel.values().size(), "A+B 合计 70% 已过阈值：" + sel);
        }

        @Test
        void 降幅分散时选不出解释者() {
            // 验收 A5：各取值贡献都 < 20%
            Map<String, Double> base = dist("A", 100, "B", 100, "C", 100, "D", 100, "E", 100);
            Map<String, Double> curr = dist("A", 85, "B", 85, "C", 85, "D", 85, "E", 85);

            Selection sel = Adtributor.select(base, curr, 0.67);

            assertFalse(sel.explained(),
                    "每个取值只解释 20%，没有任何一个组合能达到 67%。"
                            + "此时必须明说'降幅分散'而不是编一个方向：" + sel);
            assertEquals(0, sel.values().size());
        }

        @Test
        void 取能解释阈值的最少取值() {
            // A 解释 50%、B 解释 40%、C 解释 10%。阈值 67% → 需要 A+B
            Map<String, Double> base = dist("A", 100, "B", 100, "C", 100);
            Map<String, Double> curr = dist("A", 0, "B", 20, "C", 80);

            Selection sel = Adtributor.select(base, curr, 0.67);

            // 总降 200。A 降 100（50%）、B 降 80（40%）、C 降 20（10%）
            assertEquals(2, sel.values().size(), "A+B = 90% ≥ 67%，两个就够：" + sel);
            assertEquals("A", sel.values().get(0).value());
            assertEquals("B", sel.values().get(1).value());
        }
    }

    @Nested
    @DisplayName("边界：总变化为零或缺失")
    class Degenerate {

        @Test
        void 总变化为零时JS散度无定义应跳过() {
            Map<String, Double> base = dist("A", 100, "B", 100);
            Map<String, Double> curr = dist("A", 100, "B", 100);

            Selection sel = Adtributor.select(base, curr, 0.67);

            assertFalse(sel.explained());
            assertNotNull(sel.skipReason(), "必须记录为什么跳过：" + sel);
            assertTrue(sel.skipReason().contains("总变化")
                    || sel.skipReason().contains("零"), sel.skipReason());
        }

        @Test
        void 基期总量为零时按全部新增处理() {
            Map<String, Double> base = dist();
            Map<String, Double> curr = dist("A", 100);

            Selection sel = Adtributor.select(base, curr, 0.67);

            assertTrue(sel.explained(), "基期为空、本期有值：全部是新增");
            assertEquals("A", sel.values().get(0).value());
        }

        @Test
        void 本期全空时结论是数据整体消失而不是某个切片() {
            // 全部取值都归零：EP 都是确定的（每个 delta = -baseValue），
            // 但"哪个切片造成的"这个问题没有意义——整个表没数据了。
            // 选出来反而误导：它会说"A 解释了 100%"，而真相是全都没了
            Map<String, Double> base = dist("A", 100, "B", 100);
            Map<String, Double> curr = dist();

            Selection sel = Adtributor.select(base, curr, 0.67);

            assertFalse(sel.explained(),
                    "本期为零时不该归因到具体切片：" + sel);
            assertNotNull(sel.skipReason(), "必须说明为什么不归因：" + sel);
        }

        @Test
        void 空输入不抛异常() {
            assertFalse(Adtributor.select(null, null, 0.67).explained());
            assertFalse(Adtributor.select(Map.of(), Map.of(), 0.67).explained());
            assertTrue(Adtributor.rank(Map.of(), Map.of(), 0.67).isEmpty());
        }

        @Test
        void 阈值必须落在零到一之间() {
            assertThrows(IllegalArgumentException.class,
                    () -> Adtributor.select(dist("A", 1), dist("A", 2), 0));
            assertThrows(IllegalArgumentException.class,
                    () -> Adtributor.select(dist("A", 1), dist("A", 2), 1.5));
        }
    }

    @Nested
    @DisplayName("evidence：每个数字都要能追溯")
    class Evidence {

        @Test
        void 每个取值都带基期本期与变化量() {
            // 需求 F5.5：每条 finding 带 evidence（参与计算的数字）
            Map<String, Double> base = dist("华东", 500, "华南", 300);
            Map<String, Double> curr = dist("华东", 190, "华南", 280);

            List<AttributedValue> ranked = Adtributor.rank(base, curr, 0.67);
            AttributedValue east = ranked.get(0);

            assertEquals(500.0, east.baseValue(), 1e-9);
            assertEquals(190.0, east.currentValue(), 1e-9);
            assertEquals(-310.0, east.delta(), 1e-9);
            assertEquals(500.0 / 800.0, east.baseShare(), 1e-9);
            assertEquals(190.0 / 470.0, east.currentShare(), 1e-9);
        }
    }
}
