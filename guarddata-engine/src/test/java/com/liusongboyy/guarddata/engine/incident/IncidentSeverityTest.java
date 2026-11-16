package com.liusongboyy.guarddata.engine.incident;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 事件严重度 = 最高异常严重度 + 异常数量加权（需求 F4.3）。
 *
 * <p>「5 个指标同时异常，比 1 个更可能是真问题」——这条加权不是装饰：
 * 它决定了告警走不走实时推送。一个被调低的权重会让多指标共振
 * 看起来跟单指标一样，而那恰恰是最该立刻看的情况。
 */
@DisplayName("事件严重度")
class IncidentSeverityTest {

    @Test
    void 单个异常时严重度就是它自己的() {
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.HIGH, 1));
        assertEquals(IncidentSeverity.MEDIUM, IncidentSeverity.of(AnomalySeverity.MEDIUM, 1));
        assertEquals(IncidentSeverity.LOW, IncidentSeverity.of(AnomalySeverity.LOW, 1));
    }

    @Test
    void 多个中等级异常合并后升为高() {
        // 3 个 MEDIUM：单看每个都不紧急，但同时异常说明是同一件事的表征
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.MEDIUM, 3));
        assertEquals(IncidentSeverity.MEDIUM, IncidentSeverity.of(AnomalySeverity.MEDIUM, 2),
                "2 个 MEDIUM 还不该升为 HIGH");
    }

    @Test
    void 单个高就是高再多也是高() {
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.HIGH, 1));
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.HIGH, 10));
    }

    @Test
    void 多个低等级异常不升为高() {
        // 低置信度的异常再多也不该实时打扰——它们本来就"只在 Web 显示"
        assertEquals(IncidentSeverity.LOW, IncidentSeverity.of(AnomalySeverity.LOW, 5));
    }

    @Test
    void 混合时按组内最高算再按数量加权() {
        // of(worst, count) 的 worst 已经是组内最高——合并时由 IncidentMerger 先取 max。
        // 这里锁住的是"按最高算"这个契约
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.MEDIUM, 3));
        assertEquals(IncidentSeverity.LOW, IncidentSeverity.of(AnomalySeverity.LOW, 2),
                "全是 LOW 时数量不升档");
    }

    @Test
    void 数量为零按单个处理而不是抛异常() {
        // 合并时可能出现"所有异常都被过滤掉"的边界，此时不该让整个事件失败
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.of(AnomalySeverity.HIGH, 0));
    }

    @Test
    void 严重度可比较且有序() {
        assertTrue(IncidentSeverity.HIGH.compareTo(IncidentSeverity.MEDIUM) > 0);
        assertTrue(IncidentSeverity.MEDIUM.compareTo(IncidentSeverity.LOW) > 0);
        assertEquals(IncidentSeverity.HIGH, IncidentSeverity.max(
                IncidentSeverity.LOW, IncidentSeverity.HIGH));
    }

    @Test
    void 空参数拒绝() {
        assertThrows(IllegalArgumentException.class, () -> IncidentSeverity.of(null, 1));
    }
}
