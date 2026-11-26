package com.liusongboyy.guarddata.engine.calibrate;

import com.liusongboyy.guarddata.engine.detect.BaselineSpec;
import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.detect.MetricPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 阈值扫描。
 *
 * <p>它回答的问题是「把 z 从 3.0 调到 3.5，会少报多少」——
 * 没有它，任何基线算法调整都是盲改。
 */
@DisplayName("阈值校准扫描")
class CalibrationSweepTest {

    private static final LocalDate D0 = LocalDate.of(2026, 10, 1);

    /** 造一批点：基线平坦，中间插入一个明显的异常。 */
    private static List<MetricPoint> withSpike(double spikeValue) {
        List<MetricPoint> out = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            out.add(new MetricPoint(1000, D0.plusDays(i).atStartOfDay(), false, null));
        }
        // 第 15 天插入异常
        out.set(15, new MetricPoint(spikeValue, D0.plusDays(15).atStartOfDay(), false, null));
        return out;
    }

    @Test
    @DisplayName("★ 阈值越高，触发次数越少")
    void higherThresholdTriggersLess() {
        // 平坦基线 + 一个 +50% 的尖峰
        var points = withSpike(1500);

        var results = CalibrationSweep.sweep(points,
                BaselineSpec.defaults(), DetectionSpec.defaults(),
                CalibrationSweep.DEFAULT_THRESHOLDS);

        assertEquals(5, results.size());
        // 触发数应当单调不增
        for (int i = 1; i < results.size(); i++) {
            assertTrue(results.get(i).triggered() <= results.get(i - 1).triggered(),
                    "阈值 %s 的触发数 %d 不该高于阈值 %s 的 %d".formatted(
                            results.get(i).threshold(), results.get(i).triggered(),
                            results.get(i - 1).threshold(), results.get(i - 1).triggered()));
        }
        // 2.0 时那个尖峰必须是 FAIL（不是 WARN）
        assertTrue(results.get(0).triggered() >= 1,
                "z=2.0 时 +50% 的尖峰应当 FAIL：" + results.get(0).describe());
    }

    @Test
    @DisplayName("★ 历史不足的点不进分母——那会把触发率稀释成看起来更宽松")
    void historyShortPointsExcluded() {
        var points = withSpike(1500);
        var results = CalibrationSweep.sweep(points,
                BaselineSpec.defaults(), DetectionSpec.defaults(), List.of(3.0));

        var r = results.get(0);
        // 最少需要 8 个历史点才能判，所以前 8 个点不该进分母
        assertTrue(r.evaluated() < points.size(),
                "evaluated=%d 应当小于总点数 %d".formatted(r.evaluated(), points.size()));
        assertTrue(r.evaluated() > 0);
    }

    @Test
    @DisplayName("★ 正常波动 + 高阈值 → 不触发（低阈值触发是正常的）")
    void normalNoiseDoesNotTriggerAtHighThreshold() {
        // 带随机噪声的真实形状。
        //
        // 刻意的取舍：用**固定种子**的伪随机，而不是完美交替的
        // 1000/1010——后者 MAD=10、σ 极小，任何点都是「异常」，
        // 而那是测试数据的缺陷，不是算法的。真实数据不会那样。
        java.util.Random rnd = new java.util.Random(42);
        List<MetricPoint> noise = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            // 均值 1000，标准差约 30 的正态噪声
            noise.add(new MetricPoint(1000 + rnd.nextGaussian() * 30,
                    D0.plusDays(i).atStartOfDay(), false, null));
        }
        var results = CalibrationSweep.sweep(noise, BaselineSpec.defaults(),
                DetectionSpec.defaults(), CalibrationSweep.DEFAULT_THRESHOLDS);

        // 高阈值应当明显比低阈值少触发。
        //
        // **不要求零触发**：这是校准工具，不是断言"算法完美"。前十几个点
        // 只有 8 个历史点，MAD 估计不稳，偶尔误报是已知的代价——
        // 而那恰是 M5 要用真实数据定阈值的理由。
        var low = results.get(0);
        var highest = results.get(results.size() - 1);
        assertTrue(highest.triggered() < low.triggered(),
                "z≥4.0 应当比 z≥2.0 少触发：" + low.describe() + " vs " + highest.describe());
        assertTrue(highest.rate() < 0.2,
                "z≥4.0 在纯噪声上的触发率不该超过 20%：" + highest.describe());
    }

    @Test
    @DisplayName("空输入 → 每个阈值都返回 0，不抛")
    void emptyInput() {
        var results = CalibrationSweep.sweep(List.of(), BaselineSpec.defaults(),
                DetectionSpec.defaults(), CalibrationSweep.DEFAULT_THRESHOLDS);
        assertEquals(5, results.size());
        assertTrue(results.stream().allMatch(r -> r.triggered() == 0 && r.evaluated() == 0));
    }

    @Test
    @DisplayName("★ 触发记录带日期与 z 值——人工标注真/假要看它")
    void triggerCarriesEvidence() {
        var results = CalibrationSweep.sweep(withSpike(5000),
                BaselineSpec.defaults(), DetectionSpec.defaults(), List.of(2.0));

        var r = results.get(0);
        assertTrue(r.triggered() >= 1);
        var t = r.dates().get(0);
        assertNotNull(t.ts());
        assertTrue(t.ts().contains("2026-10"), t.ts());
        assertTrue(t.z() != 0, "z 值必须记下来，否则无法判断这条触发是否合理");
        assertNotNull(t.status());
    }

    @Test
    @DisplayName("扫描多个阈值时基线只算一次——结果与单独跑一致")
    void baselineSharedAcrossThresholds() {
        var points = withSpike(2000);
        var multi = CalibrationSweep.sweep(points, BaselineSpec.defaults(),
                DetectionSpec.defaults(), List.of(3.0, 5.0));

        var single3 = CalibrationSweep.sweep(points, BaselineSpec.defaults(),
                DetectionSpec.defaults(), List.of(3.0));
        var single5 = CalibrationSweep.sweep(points, BaselineSpec.defaults(),
                DetectionSpec.defaults(), List.of(5.0));

        assertEquals(single3.get(0).triggered(), multi.get(0).triggered());
        assertEquals(single5.get(0).triggered(), multi.get(1).triggered());
    }

    @Test
    @DisplayName("withThreshold 只改 z，其它判定规则保持不变")
    void thresholdCopyPreservesOtherRules() {
        var base = DetectionSpec.defaults();
        var copy = CalibrationSweep.withThreshold(base, 4.0);

        assertEquals(4.0, copy.zThresholdFull());
        assertEquals(base.direction(), copy.direction());
        assertEquals(base.kind(), copy.kind());
        assertEquals(base.lowRatioFloor(), copy.lowRatioFloor());
        assertEquals(base.periodCompare(), copy.periodCompare());
    }
}
