package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 判定配置的输入契约。
 *
 * <p>重点在「采样阈值不得低于全量阈值」与「WARN 必须比 FAIL 容易触发」——
 * 这两条写反了都不会报错，只会让告警的灵敏度方向反过来。
 */
@DisplayName("判定配置")
class DetectionSpecTest {

    @Test
    void 默认值就是文档里那些数字() {
        DetectionSpec d = DetectionSpec.defaults();
        assertEquals(3.0, d.zThresholdFull(), 1e-12);
        assertEquals(4.0, d.zThresholdSampled(), 1e-12, "feasibility §2.3 冷启动 z=4");
        assertEquals(2.5, d.zThresholdWarn(), 1e-12, "需求 §5.3 的 WARN 2.5");
        assertEquals(0.005, d.lowRatioFloor(), 1e-12, "ADR-0003 的可判定下限 0.5%");
        assertEquals(0.05, d.sampledMinDeviation(), 1e-12, "§5.3 的 5% 偏离要求");
        assertEquals(0.5, d.naiveChangeThreshold(), 1e-12, "§2.3 的大幅变化 50%");
    }

    @Test
    void 采样阈值低于全量阈值直接拒绝() {
        // 写反说明配置错了，而症状是"采样比全量还敏感"——方向反了但看起来一切正常
        assertThrows(IllegalArgumentException.class,
                () -> new DetectionSpec(Direction.TWO_SIDED, 4.0, 3.0, 2.5,
                        MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0));
    }

    @Test
    void WARN阈值必须低于FAIL阈值() {
        assertThrows(IllegalArgumentException.class,
                () -> new DetectionSpec(Direction.TWO_SIDED, 3.0, 4.0, 3.0,
                        MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new DetectionSpec(Direction.TWO_SIDED, 3.0, 4.0, 5.0,
                        MetricKind.COUNT, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0));
    }

    @Test
    void 采样阈值与全量阈值相等是允许的() {
        // 某些指标采样对结果无影响（如服务端预聚合），此时不放开也合理
        DetectionSpec s = new DetectionSpec(Direction.TWO_SIDED, 3.0, 3.0, 2.5,
                MetricKind.AGGREGATE, 0.005, 0.05, 1.5, 0.5, null, null, null, 0.3, 0);
        assertEquals(3.0, s.failZ(true), 1e-12);
    }

    @Test
    void 采样时WARN阈值按同比例抬高() {
        DetectionSpec s = DetectionSpec.defaults();
        // 2.5 × (4/3) ≈ 3.333：不与 FAIL 同比例抬高的话，
        // 会出现"WARN 比 FAIL 更容易触发"的荒谬情况
        assertEquals(2.5, s.warnZ(false), 1e-12);
        assertEquals(2.5 * 4.0 / 3.0, s.warnZ(true), 1e-12);
        assertTrue(s.warnZ(true) < s.failZ(true), "WARN 仍须低于 FAIL");
    }

    @Test
    void 方向语义() {
        assertTrue(Direction.LOWER.caresAbout(-10), "行数下跌要关心");
        assertFalse(Direction.LOWER.caresAbout(10), "行数上涨不关心：可能是促销");
        assertTrue(Direction.UPPER.caresAbout(0.01), "空值率上涨要关心");
        assertFalse(Direction.UPPER.caresAbout(-0.01));
        assertTrue(Direction.TWO_SIDED.caresAbout(1));
        assertTrue(Direction.TWO_SIDED.caresAbout(-1));
    }

    @Test
    void 未知方向拒绝而不回落双侧() {
        // 回落双侧会让"只关心下跌"静默变成"涨跌都报"，噪音翻倍
        assertThrows(IllegalArgumentException.class, () -> Direction.parse("SIDEWAYS"));
        assertEquals(Direction.TWO_SIDED, Direction.parse(null));
        assertEquals(Direction.LOWER, Direction.parse(" lower "));
    }

    @Test
    void 三种预设的语义差别() {
        assertEquals(Direction.LOWER, DetectionSpec.countLower().direction());
        assertEquals(Direction.UPPER, DetectionSpec.ratioUpper().direction());
        assertEquals(MetricKind.RATIO, DetectionSpec.ratioUpper().kind());
        assertEquals(MetricKind.AGGREGATE, DetectionSpec.aggregate().kind());
        assertEquals(3.5, DetectionSpec.aggregate().zThresholdSampled(), 1e-12,
                "聚合对比率对采样更稳，容差放得少一些");
    }
}
