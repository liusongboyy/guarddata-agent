package com.liusongboyy.guarddata.engine.detect;

import com.liusongboyy.guarddata.engine.compare.PeriodCompare;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 固定上下限：**业务硬约束**。
 *
 * <p>它与统计阈值完全不同：不看历史、不算 z，超过/低于就直接报。
 * 典型场景是「空值率必须为 0」「行数不得为 0」这类业务上的绝对要求。
 */
@DisplayName("固定上下限")
class FixedBoundsTest {

    private static Baseline baseline(double center) {
        return new Baseline(BaselineMode.MAD, center, 1.0, 20, false, null,
                Confidence.HIGH, 0.005, false, "");
    }

    @Test
    void 超过上限判FAIL() {
        DetectionSpec spec = DetectionSpec.ratioUpper().withFixedBounds(0.01, null);
        // 空值率 3% 超过上限 1%
        Verdict v = VerdictEvaluator.evaluate(0.03, baseline(0.03), spec,
                false, null, BaselineMode.MAD);
        assertEquals(VerdictStatus.FAIL, v.status());
        assertTrue(v.triggeredBy().contains("硬约束"), v.triggeredBy());
        assertTrue(v.triggeredBy().contains("上限"), v.triggeredBy());
    }

    @Test
    void 低于下限判FAIL() {
        // 行数不得为 0：下限 1
        DetectionSpec spec = DetectionSpec.countLower().withFixedBounds(null, Double.valueOf(1.0));
        Verdict v = VerdictEvaluator.evaluate(0.0, baseline(0), spec,
                false, null, BaselineMode.MAD);
        assertEquals(VerdictStatus.FAIL, v.status());
        assertTrue(v.triggeredBy().contains("下限"), v.triggeredBy());
    }

    @Test
    void 在范围内不触发() {
        DetectionSpec spec = DetectionSpec.defaults().withFixedBounds(Double.valueOf(100), Double.valueOf(10));
        Verdict v = VerdictEvaluator.evaluate(50.0, baseline(50), spec,
                false, null, BaselineMode.MAD);
        assertNotEquals(VerdictStatus.FAIL, v.status());
        assertFalse(v.triggeredBy().contains("硬约束"), v.triggeredBy());
    }

    @Test
    void 硬约束排在基线可判性之前() {
        // 空值率必须为 0：即使历史不足（NONE 模式），硬约束仍然生效。
        // 排在之后的话，新表头两周的硬约束检查会全部报"积累基线中"
        Baseline noHistory = BaselineCalculator.compute(
                java.util.List.of(), BaselineSpec.defaults(),
                java.time.LocalDateTime.of(2026, 11, 15, 0, 0));
        DetectionSpec spec = DetectionSpec.ratioUpper().withFixedBounds(Double.valueOf(0.0), null);

        Verdict v = VerdictEvaluator.evaluate(0.05, noHistory, spec,
                false, null, BaselineMode.NONE);
        assertEquals(VerdictStatus.FAIL, v.status(),
                "硬约束不依赖历史，不该被 OBSERVING 挡掉");
    }

    @Test
    void 上下限都配时上限先判() {
        // 上限先判："太多了"通常比"太少了"更紧急（如空值率涨 vs 行数跌）。
        // 这里验证的是判定顺序：两侧都在范围内时都不触发
        DetectionSpec spec = DetectionSpec.defaults()
                .withFixedBounds(Double.valueOf(100), Double.valueOf(10));
        Verdict v = VerdictEvaluator.evaluate(50.0, baseline(50), spec,
                false, null, BaselineMode.MAD);
        assertNotEquals(VerdictStatus.FAIL, v.status());

        // 超上限 → 触发且说明是上限
        Verdict over = VerdictEvaluator.evaluate(150.0, baseline(150), spec,
                false, null, BaselineMode.MAD);
        assertEquals(VerdictStatus.FAIL, over.status());
        assertTrue(over.triggeredBy().contains("上限"), over.triggeredBy());

        // 低于下限 → 触发且说明是下限
        Verdict under = VerdictEvaluator.evaluate(5.0, baseline(5), spec,
                false, null, BaselineMode.MAD);
        assertEquals(VerdictStatus.FAIL, under.status());
        assertTrue(under.triggeredBy().contains("下限"), under.triggeredBy());
    }

    @Test
    void 下限大于上限被拒绝() {
        assertThrows(IllegalArgumentException.class,
                () -> DetectionSpec.defaults().withFixedBounds(Double.valueOf(10), Double.valueOf(20)));
    }
}
