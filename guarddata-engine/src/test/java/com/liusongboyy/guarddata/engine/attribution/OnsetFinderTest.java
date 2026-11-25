package com.liusongboyy.guarddata.engine.attribution;

import com.liusongboyy.guarddata.engine.attribution.OnsetFinder.Point;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 异常起始时间定位。
 *
 * <p>错误方向是"定早了"：把一次偶发波动报成起点，人会去查一个
 * 什么都没发生的日期。所以这里反复验证"单个越界点不算起点"。
 */
@DisplayName("异常起始时间")
class OnsetFinderTest {

    private static final LocalDate D0 = LocalDate.of(2026, 11, 10);

    /** 造一天的点：基带固定 [90, 110]。 */
    private static Point p(int offset, double value) {
        return new Point(D0.plusDays(offset), value, 90.0, 110.0);
    }

    @Test
    @DisplayName("★ 最近连续偏离 → 起点是最早那次连续偏离的第一天")
    void onsetIsStartOfTrailingRun() {
        var series = List.of(
                p(0, 100), p(1, 100), p(2, 100), p(3, 100),   // 正常
                p(4, 60), p(5, 58), p(6, 55));                // 连续偏离

        var r = OnsetFinder.find(series);

        assertEquals(D0.plusDays(4), r.onset());
        assertEquals(3, r.durationDays(), "11-14 到 11-16 共 3 天");
        assertEquals(1, r.findings().size());
    }

    @Test
    @DisplayName("★ 单个越界点不算起点——3σ 下本来就有约 0.3% 的点越界")
    void singleSpikeIsNotOnset() {
        var series = List.of(
                p(0, 100), p(1, 100), p(2, 100), p(3, 100), p(4, 100),
                p(5, 60),                      // 孤立的越界点（噪声）
                p(6, 100), p(7, 100), p(8, 100), p(9, 55));   // 最后一次是真的

        var r = OnsetFinder.find(series);

        assertEquals(D0.plusDays(9), r.onset(),
                "第 5 天的孤立越界不该被当成起点");
        assertEquals(1, r.durationDays());
    }

    @Test
    @DisplayName("窗口内全部正常 → 明说找不到，不编一个日期")
    void noOutlier() {
        var series = List.of(p(0, 100), p(1, 101), p(2, 99), p(3, 100));
        var r = OnsetFinder.find(series);

        assertNull(r.onset());
        assertNotNull(r.skipReason());
        assertTrue(r.skipReason().contains("没有点超出基带"), r.skipReason());
    }

    @Test
    @DisplayName("★ 起点落在窗口最早处要标注「可能更早」")
    void truncatedAtWindowStart() {
        var series = List.of(p(0, 60), p(1, 58), p(2, 55));
        var r = OnsetFinder.find(series);

        assertEquals(D0, r.onset());
        boolean warned = r.findings().get(0).evidence().values().stream()
                .anyMatch(v -> String.valueOf(v).contains("可能更早"));
        assertTrue(warned, "起点贴着窗口边界时必须说明：" + r.findings().get(0).evidence());
    }

    @Test
    @DisplayName("基带缺失的点不能被当成正常")
    void missingBandIsNotNormal() {
        var series = List.of(
                new Point(D0, 100, null, null),        // 没有基带
                new Point(D0.plusDays(1), 100, null, null),
                p(2, 100), p(3, 100), p(4, 100),
                p(5, 60), p(6, 55));

        var r = OnsetFinder.find(series);
        assertEquals(D0.plusDays(5), r.onset());
    }

    @Test
    @DisplayName("空输入 → 跳过而不是抛")
    void emptyInput() {
        assertNotNull(OnsetFinder.find((List<Point>) null).skipReason());
        assertNotNull(OnsetFinder.find(List.<Point>of()).skipReason());
    }

    @Test
    @DisplayName("同一天多个点取最后一个（补跑覆盖）")
    void sameDayTakesLast() {
        var series = List.of(
                new Point(D0, 100, 90.0, 110.0),
                new Point(D0, 100, 90.0, 110.0),
                new Point(D0.plusDays(1), 50, 90.0, 110.0));   // 偏离

        var r = OnsetFinder.find(series);
        assertEquals(D0.plusDays(1), r.onset());
        assertEquals(2, r.scanned(), "同一天只算一个点");
    }
}
