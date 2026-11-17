package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 采集值 + 历史 → 基线 + 判定 的一体化编排。
 *
 * <h2>为什么把这一步也放进 engine</h2>
 *
 * <p>它是"给定事实算出结论"的全部逻辑，而这正是 M5 的 Calibrate CLI 要重放的东西：
 * 拿历史上的指标点、换个阈值、再算一遍看误报。如果这段编排散在 service 里
 * （读库、调 engine、写库混在一起），CLI 就没法复用——而 CLI 是
 * 「改了阈值会怎样」唯一能回答的地方。
 *
 * <p>所以这里是纯函数：历史点是入参，不是从库里查的。
 */
@DisplayName("指标评估编排")
class MetricEvaluatorTest {

    private static final LocalDateTime D0 = LocalDateTime.of(2026, 11, 15, 0, 0);

    private static List<MetricPoint> history(double... values) {
        List<MetricPoint> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            out.add(MetricPoint.full(values[i], D0.plusDays(i)));
        }
        return out;
    }

    private static MetricEvaluator.Request req(Double current, List<MetricPoint> history,
                                               boolean sampled, String failure) {
        return new MetricEvaluator.Request(current, history,
                BaselineSpec.defaults(), DetectionSpec.defaults(), sampled, failure,
                D0.plusDays(history.size()));
    }

    @Nested
    @DisplayName("正常路径")
    class HappyPath {

        @Test
        void 正常值给出基线且判PASS() {
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    req(100.0, history(100, 101, 99, 100, 102, 98, 100, 101), false, null));

            assertEquals(VerdictStatus.PASS, r.verdict().status());
            assertEquals(BaselineMode.MAD, r.baseline().mode());
            assertEquals(100.0, r.baseline().center(), 1e-9);
        }

        @Test
        void 突增给出FAIL且带上依据() {
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    req(150.0, history(100, 101, 99, 100, 102, 98, 100, 101), false, null));

            assertEquals(VerdictStatus.FAIL, r.verdict().status());
            assertTrue(r.verdict().triggeredBy().contains("z"), r.verdict().triggeredBy());
            assertEquals(0.5, r.verdict().deviation(), 1e-9, "偏离 +50% 是业务语言");
        }

        @Test
        void 历史不足时只观察但仍给基线对象() {
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    req(100.0, history(100, 101), false, null));

            assertEquals(VerdictStatus.OBSERVING, r.verdict().status());
            assertEquals(BaselineMode.NAIVE, r.baseline().mode());
            // 基线对象必须存在：UI 的"积累基线中 (2/8)"要读 historySize
            assertEquals(2, r.baseline().historySize());
        }

        @Test
        void 零历史时基线是NONE且不做判定() {
            MetricEvaluator.Result r = MetricEvaluator.evaluate(req(100.0, List.of(), false, null));
            assertEquals(VerdictStatus.OBSERVING, r.verdict().status());
            assertEquals(BaselineMode.NONE, r.baseline().mode());
            assertEquals(0, r.baseline().historySize());
        }
    }

    @Nested
    @DisplayName("执行失败")
    class Failure {

        @Test
        void 采集失败是ERROR且不参与基线() {
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    req(null, history(100, 100, 100, 100, 100, 100, 100, 100),
                            false, "连接超时"));

            assertEquals(VerdictStatus.ERROR, r.verdict().status());
            assertTrue(r.verdict().triggeredBy().contains("连接超时"));
            assertFalse(r.verdict().status().producesMetricPoint(),
                    "ERROR 不写指标点——否则基线里会混进 0");
        }

        @Test
        void 采集失败时即使历史充足也不判PASS() {
            // 这是最严重的失败形态：监控静默失效看起来像数据健康
            MetricEvaluator.Result r = MetricEvaluator.evaluate(
                    req(null, history(100, 101, 99, 100, 102, 98, 100, 101, 100, 101),
                            false, "SQL 语法错误"));
            assertEquals(VerdictStatus.ERROR, r.verdict().status());
            assertNotEquals(VerdictStatus.PASS, r.verdict().status());
        }
    }

    @Nested
    @DisplayName("固定阈值优先于动态基线")
    class FixedFirst {

        @Test
        void 固定上限命中即FAIL不看z() {
            // 空值率必须为 0：平时也常有 0.1% 时，动态基线会说"这很正常"
            MetricEvaluator.Request r = new MetricEvaluator.Request(
                    0.002, history(0.001, 0.0012, 0.0009, 0.0011, 0.0010, 0.0013, 0.0008, 0.0011),
                    BaselineSpec.defaults(), DetectionSpec.ratioUpper().withFixedUpper(0.001),
                    false, null, D0.plusDays(8));

            MetricEvaluator.Result result = MetricEvaluator.evaluate(r);
            assertEquals(VerdictStatus.FAIL, result.verdict().status());
            assertTrue(result.verdict().triggeredBy().contains("硬约束"), result.verdict().triggeredBy());
        }
    }

    @Nested
    @DisplayName("采样")
    class Sampling {

        @Test
        void 采样当期只拿采样历史且置信度封顶() {
            List<MetricPoint> h = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                h.add(new MetricPoint(10.0 + i, D0.plusDays(i), true, 0.01));
            }
            MetricEvaluator.Result r = MetricEvaluator.evaluate(new MetricEvaluator.Request(
                    40.0, h, BaselineSpec.defaults().withSampleRatio(0.01),
                    DetectionSpec.defaults(), true, null, D0.plusDays(20)));

            assertEquals(20, r.baseline().historySize());
            assertEquals(Confidence.MEDIUM, r.baseline().confidence(), "采样封顶 MEDIUM");
        }

        @Test
        void 采样低比率判跳过并说明原因() {
            // 历史也必须是采样点：全量历史 + 采样当期会被过滤成空历史，
            // 那样得到的 OBSERVING 是"没历史"，不是"不可判"
            List<MetricPoint> h = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                h.add(new MetricPoint(0.001 + i * 0.00001, D0.plusDays(i), true, 0.01));
            }
            MetricEvaluator.Result r = MetricEvaluator.evaluate(new MetricEvaluator.Request(
                    0.002, h, BaselineSpec.defaults().withSampleRatio(0.01),
                    DetectionSpec.ratioUpper(), true, null, D0.plusDays(8)));

            assertEquals(VerdictStatus.SKIP_RECORD_ONLY, r.verdict().status());
            assertTrue(r.verdict().triggeredBy().contains("采样"), r.verdict().triggeredBy());
        }

        @Test
        void 全量历史配采样当期会被过滤成空历史() {
            // 这是过滤方向正确的直接后果，值得锁住：
            // 采样当期拿全量历史比会系统性偏低（ADR-0003 风险 1），
            // 所以宁可报"没历史"，也不许混着算
            MetricEvaluator.Result r = MetricEvaluator.evaluate(new MetricEvaluator.Request(
                    0.002, history(0.001, 0.001, 0.001, 0.001, 0.001, 0.001, 0.001, 0.001),
                    BaselineSpec.defaults().withSampleRatio(0.01),
                    DetectionSpec.ratioUpper(), true, null, D0.plusDays(8)));

            assertEquals(BaselineMode.NONE, r.baseline().mode());
            assertEquals(0, r.baseline().historySize());
        }
    }

    @Nested
    @DisplayName("输入契约")
    class InputContract {

        @Test
        void 空配置直接拒绝() {
            assertThrows(IllegalArgumentException.class,
                    () -> MetricEvaluator.evaluate(null));
            assertThrows(IllegalArgumentException.class,
                    () -> new MetricEvaluator.Request(1.0, List.of(), null,
                            DetectionSpec.defaults(), false, null, D0));
            assertThrows(IllegalArgumentException.class,
                    () -> new MetricEvaluator.Request(1.0, List.of(), BaselineSpec.defaults(),
                            null, false, null, D0));
            assertThrows(IllegalArgumentException.class,
                    () -> new MetricEvaluator.Request(1.0, null, BaselineSpec.defaults(),
                            DetectionSpec.defaults(), false, null, D0));
        }

        @Test
        void 目标时间决定哪些历史参与() {
            // 历史里有未来点，不能被用上（补跑历史分区时会遇到）
            List<MetricPoint> h = new ArrayList<>(history(100, 100, 100, 100, 100, 100, 100, 100));
            h.add(MetricPoint.full(999999, D0.plusDays(30)));
            MetricEvaluator.Result r = MetricEvaluator.evaluate(new MetricEvaluator.Request(
                    100.0, h, BaselineSpec.defaults(), DetectionSpec.defaults(), false, null,
                    D0.plusDays(8)));
            assertEquals(8, r.baseline().historySize());
            assertTrue(r.baseline().center() < 200);
        }
    }
}
