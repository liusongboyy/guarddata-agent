package com.liusongboyy.guarddata.engine.hypothesis;

import com.liusongboyy.guarddata.engine.attribution.Finding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 假设生成的三道闸门。
 *
 * <h2>最重要的两条断言</h2>
 *
 * <p>issue 05 明确要求：<b>出现 evidence 之外的数字时整条假设被丢弃</b>，
 * 以及<b>全部丢弃时输出「证据不足」而不是编一个</b>。
 *
 * <p>第二条尤其重要——这类机制没有测试断言就会慢慢退化：
 * 某次"为了让它总能给出结论"的改动，会让整个产品退回"LLM 随便说说"。
 */
@DisplayName("假设生成")
class HypothesisWriterTest {

    /** 一条带 evidence 的 L2 finding。 */
    private static final Finding L2 = Finding.builder(Finding.Layer.L2,
                    "维度「region_code」上 华东 合计解释了 82% 的变化")
            .evidence("基期", "10000")
            .evidence("本期", "1800")
            .evidence("变化", "-8200")
            .evidence("EP", "0.82")
            .build();

    private static final ActionabilityChecker.Context CTX =
            new ActionabilityChecker.Context(
                    "fact_order", "订单事实表", "表行数", null,
                    List.of("region_code", "channel_code", "华东"),
                    List.of("11-13", "2026-11-13"));

    private static HypothesisSource stub(String reply) {
        return prompt -> reply;
    }

    @Test
    @DisplayName("★ 引用了 evidence 之外的数字 → 整条假设被丢弃")
    void rejectsUnknownNumber() {
        var r = HypothesisWriter.write(
                stub("华东区订单量下降 38%，建议查 11-13 华东的定价配置"),
                List.of(L2), CTX, "prompt");

        assertTrue(r.empty(), "38% 不在 evidence 里，整条必须丢弃：" + r.hypotheses());
        assertEquals(1, r.rejected().size());
        assertTrue(r.rejected().get(0).rejectedReason().contains("38"),
                r.rejected().get(0).rejectedReason());
        assertNotNull(r.emptyReason());
        assertTrue(r.emptyReason().contains("证据不足"), r.emptyReason());
    }

    @Test
    @DisplayName("★ 全部假设被拒时输出「证据不足」，不编一个")
    void allRejectedSaysInsufficient() {
        var r = HypothesisWriter.write(
                stub("订单量下降 99%\n建议加强数据监控"),
                List.of(L2), CTX, "prompt");

        assertTrue(r.empty());
        assertEquals(2, r.rejected().size());
        assertEquals("证据不足以给出可能原因。已排除 2 条不合格的推断。", r.emptyReason());
    }

    @Test
    @DisplayName("evidence 里的数字可以引用（含百分比形态与舍入）")
    void acceptsKnownNumbers() {
        // EP=0.82 → 82%；变化 -8200 → 8200
        var r = HypothesisWriter.write(
                stub("华东解释了 82% 的变化，建议查 11-13 华东的定价配置"),
                List.of(L2), CTX, "prompt");

        assertEquals(1, r.hypotheses().size(), "被拒：" + r.rejected());
        assertEquals(Hypothesis.Tier.SUPPORTED, r.hypotheses().get(0).tier());
        assertTrue(r.hypotheses().get(0).cardEligible());
    }

    @Test
    @DisplayName("★ 套话建议（无具体对象）→ 丢弃")
    void rejectsVagueAdvice() {
        var r = HypothesisWriter.write(
                stub("华东贡献了 82% 的变化，建议加强数据监控"),
                List.of(L2), CTX, "prompt");

        assertTrue(r.empty(), "「加强数据监控」不可执行，必须丢：" + r.hypotheses());
        assertTrue(r.rejected().get(0).rejectedReason().contains("套话"),
                r.rejected().get(0).rejectedReason());
    }

    @Test
    @DisplayName("模型不可用 → 降级为机械拼接，并标注原因")
    void degradesWhenModelMissing() {
        var r = HypothesisWriter.write(null, List.of(L2), CTX, "prompt");

        assertFalse(r.modelUsed());
        assertNotNull(r.fallbackText());
        assertTrue(r.fallbackText().contains("华东"), r.fallbackText());
        assertEquals("完整归因不可用（模型未配置）。下面是确定性事实的原文。",
                r.emptyReason());
    }

    @Test
    @DisplayName("模型抛异常 → 也降级，不让整次归因失败")
    void degradesOnModelError() {
        HypothesisSource boom = prompt -> {
            throw new IllegalStateException("timeout");
        };
        var r = HypothesisWriter.write(boom, List.of(L2), CTX, "prompt");

        assertFalse(r.modelUsed());
        assertNotNull(r.fallbackText());
    }

    @Test
    @DisplayName("最多保留 3 条")
    void capsAtThree() {
        var r = HypothesisWriter.write(
                stub("华东有问题，查 11-13 华东\norder\n华东第二\n华东第三\n华东第四"),
                List.of(L2), CTX, "prompt");
        assertTrue(r.hypotheses().size() <= 3);
    }

    @Test
    @DisplayName("模型声明证据不足 → 记为 INSUFFICIENT，不进卡片")
    void insufficientTier() {
        var r = HypothesisWriter.write(
                stub("证据不足，无法确定 11-13 华东的具体原因"),
                List.of(L2), CTX, "prompt");

        assertEquals(1, r.hypotheses().size(), "被拒：" + r.rejected());
        assertEquals(Hypothesis.Tier.INSUFFICIENT, r.hypotheses().get(0).tier());
        assertFalse(r.hypotheses().get(0).cardEligible(), "证据不足不该进告警卡片");
    }

    @Test
    @DisplayName("中文单位「万」能正确换算（chatdata 的白名单没有这一条）")
    void understandsChineseUnits() {
        Finding big = Finding.builder(Finding.Layer.L1, "行数 1234567")
                .evidence("当前行数", "1234567").build();

        // 123.4 万 = 1234000，与 1234567 的相对差 0.05%，在容差内
        var r = HypothesisWriter.write(
                stub("fact_order 当前约 123.4 万行，查 11-13 的加载"),
                List.of(big), CTX, "prompt");

        assertEquals(1, r.hypotheses().size(), "被拒：" + r.rejected());
    }

    @Test
    @DisplayName("★ 可以引用归因阈值 67%——它是算法参数，不是编的数字")
    void allowsAttributionThreshold() {
        // 模型解释"为什么另外三个维度没归因到"时会用到阈值。
        // 不放行的话，这条有价值的补充说明会被整条丢弃
        var r = HypothesisWriter.write(
                stub("华东贡献了 82% 的变化；另外三个维度降幅分散，没有单一切片超过 67%"),
                List.of(L2), CTX, "prompt");

        assertEquals(1, r.hypotheses().size(), "被拒：" + r.rejected());
        assertTrue(r.hypotheses().get(0).text().contains("67%"));
    }

    @Test
    @DisplayName("★ 但阈值附近的其它数字仍会被拦（66% / 68% 都是编的）")
    void nearThresholdIsStillRejected() {
        var r = HypothesisWriter.write(
                stub("华东贡献了 82% 的变化，某切片超过 68%"),
                List.of(L2), CTX, "prompt");

        assertTrue(r.empty(), "68% 不在白名单里：" + r.hypotheses());
        assertTrue(r.rejected().get(0).rejectedReason().contains("68"),
                r.rejected().get(0).rejectedReason());
    }

    @Test
    @DisplayName("没有 findings → 不产出假设")
    void noFindings() {
        var r = HypothesisWriter.write(stub("x"), List.of(), CTX, "prompt");
        assertTrue(r.empty());
    }
}
