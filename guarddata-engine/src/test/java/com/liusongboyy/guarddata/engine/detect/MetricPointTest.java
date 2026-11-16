package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 指标点与其采样标记的输入契约。
 *
 * <p>这里锁住的是「采样必须带比例」——ADR-0003 把 {@code sampled} 与
 * {@code sample_ratio} 定为必填两列，理由是不能拿全量历史去比采样当期。
 * 若允许 {@code sampled=true} 而比例为空，那个比较就无从做起，
 * 而失败形态是「数字不对」：不报错，只是基线系统性偏移。
 */
@DisplayName("指标点")
class MetricPointTest {

    private static final LocalDateTime TS = LocalDateTime.of(2026, 11, 15, 0, 0);

    @Test
    void 全量点不带采样比例() {
        MetricPoint p = MetricPoint.full(1234, TS);
        assertFalse(p.sampled());
        assertNull(p.sampleRatio());
    }

    @Test
    void 采样点必须带比例() {
        // 构造期就拒绝，而不是等 BaselineCalculator 里做比较时才发现
        assertThrows(IllegalArgumentException.class, () -> new MetricPoint(1, TS, true, null));
    }

    @Test
    void 采样比例必须落在零到一之间() {
        assertThrows(IllegalArgumentException.class, () -> new MetricPoint(1, TS, true, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new MetricPoint(1, TS, true, 1.5));
        // 1.0 表示全量，不该走采样分支
        assertThrows(IllegalArgumentException.class, () -> new MetricPoint(1, TS, true, 1.0));
    }

    @Test
    void 全量点带比例也拒绝() {
        // 全量点带比例是自相矛盾的。放过它会让 BaselineCalculator 的两条过滤分支都命中
        assertThrows(IllegalArgumentException.class, () -> new MetricPoint(1, TS, false, 0.01));
    }

    @Test
    void 业务时间不能为空() {
        assertThrows(IllegalArgumentException.class, () -> MetricPoint.full(1, null));
    }
}
