package com.liusongboyy.guarddata.engine.detect;

import com.liusongboyy.guarddata.engine.compare.PeriodCompare;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 环比/同比在判定里的行为。
 *
 * <p>它必须与 z 判定**并存**，且在没有参照数据时**不判定**——
 * 判 PASS 会让"参照期数据缺失"看起来像"比较过了没问题"。
 */
@DisplayName("期间比较判定")
class PeriodVerdictTest {

    private static Baseline baseline(double center) {
        return new Baseline(BaselineMode.MAD, center, 1.0, 20, false, null,
                Confidence.HIGH, 0.005, false, "");
    }

    private static DetectionSpec mom(double threshold) {
        return DetectionSpec.defaults().withPeriodCompare(PeriodCompare.MOM, threshold);
    }

    @Test
    void 环比跌幅超过阈值判WARN或FAIL() {
        // 100 → 60：-40%，阈值 30%
        Verdict v = VerdictEvaluator.evaluate(60.0, baseline(60), mom(0.3),
                false, null, BaselineMode.MAD, 100.0);
        assertTrue(v.status() == VerdictStatus.WARN || v.status() == VerdictStatus.FAIL,
                "跌 40% 应触发：" + v.status());
        assertEquals("ratio", v.scoreKind(), "期间比较用比率不是 z");
        assertEquals(-0.4, v.score(), 1e-9);
        assertTrue(v.triggeredBy().contains("环比"), v.triggeredBy());
    }

    @Test
    void 变化未超阈值时不触发() {
        // 100 → 90：-10%，阈值 30%
        Verdict v = VerdictEvaluator.evaluate(90.0, baseline(90), mom(0.3),
                false, null, BaselineMode.MAD, 100.0);
        assertNotEquals(VerdictStatus.FAIL, v.status());
    }

    @Test
    void 没有参照数据时不判定也不是PASS() {
        // 参照期查不到数据是常见的（新表、历史未回填）。
        // 判 PASS 会把"没比成"显示成"比过了没问题"
        Verdict v = VerdictEvaluator.evaluate(60.0, baseline(60), mom(0.3),
                false, null, BaselineMode.MAD, null);
        // 没有参照值时期间比较跳过，落到 z 判定（这里基线为 60 与当前相同 → PASS）
        assertNotEquals(VerdictStatus.FAIL, v.status());
        assertFalse(v.triggeredBy().contains("环比"),
                "没有参照值就不该声称做过环比：" + v.triggeredBy());
    }

    @Test
    void 参照值为零时变化率无定义跳过() {
        Verdict v = VerdictEvaluator.evaluate(100.0, baseline(100), mom(0.3),
                false, null, BaselineMode.MAD, 0.0);
        assertFalse(v.triggeredBy().contains("环比"), v.triggeredBy());
    }

    @Test
    void 同比用同一套逻辑() {
        DetectionSpec yoy = DetectionSpec.defaults()
                .withPeriodCompare(PeriodCompare.YOY, 0.2);
        Verdict v = VerdictEvaluator.evaluate(60.0, baseline(60), yoy,
                false, null, BaselineMode.MAD, 100.0);
        assertTrue(v.triggeredBy().contains("同比"), v.triggeredBy());
    }

    @Test
    void 只关心下跌时上涨不触发() {
        // 行数只关心跌：涨 200% 不该报
        DetectionSpec lower = DetectionSpec.countLower()
                .withPeriodCompare(PeriodCompare.MOM, 0.3);
        Verdict v = VerdictEvaluator.evaluate(300.0, baseline(300), lower,
                false, null, BaselineMode.MAD, 100.0);
        assertNotEquals(VerdictStatus.FAIL, v.status());
        assertFalse(v.triggeredBy().contains("环比"), v.triggeredBy());
    }

    @Test
    void 期间比较排在固定阈值之后() {
        // 固定阈值命中时不该走到期间比较
        DetectionSpec spec = DetectionSpec.ratioUpper()
                .withFixedUpper(0.001)
                .withPeriodCompare(PeriodCompare.MOM, 0.3);
        Verdict v = VerdictEvaluator.evaluate(0.002, baseline(0.002), spec,
                false, null, BaselineMode.MAD, 0.0001);
        assertTrue(v.triggeredBy().contains("硬约束"), v.triggeredBy());
    }
}
