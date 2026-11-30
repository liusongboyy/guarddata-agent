package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 判定。
 *
 * <p>锁住 architecture §5.2 的判定顺序（**不可调换**）与 §5.3 的采样容差放宽。
 * 第一步是「执行是否成功」——它排在最前面，因为 {@code ERROR} 被当成
 * {@code PASS} 是本项目最严重的失败形态（GLOSSARY「判定」）。
 */
@DisplayName("判定")
class VerdictEvaluatorTest {

    private static final LocalDateTime D0 = LocalDateTime.of(2026, 11, 15, 0, 0);

    private static Baseline baseline(double center, double sigma, int history,
                                     Confidence confidence) {
        return new Baseline(BaselineMode.MAD, center, sigma, history, false, null,
                confidence, 0.005, false, "");
    }

    /** 8 点历史，值 100±2，中心 100。 */
    private static Baseline normalBaseline() {
        double[] v = {100, 101, 99, 100, 102, 98, 100, 101};
        List<MetricPoint> h = new ArrayList<>();
        for (int i = 0; i < v.length; i++) {
            h.add(MetricPoint.full(v[i], D0.plusDays(i)));
        }
        return BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(8));
    }

    private static DetectionSpec spec() {
        return DetectionSpec.defaults();
    }

    @Nested
    @DisplayName("第一步：执行失败优先于一切")
    class ExecutionFailure {

        @Test
        void 执行失败是ERROR不是FAIL也不是PASS() {
            Verdict v = VerdictEvaluator.executionFailed("连接超时", spec());
            assertEquals(VerdictStatus.ERROR, v.status());
            assertTrue(v.triggeredBy().contains("执行"), "triggeredBy 要说明执行失败：" + v.triggeredBy());
            // ERROR 会告警，但置信度不能是 HIGH——那会走实时推送，措辞却还是"数据异常"
            assertNotEquals(Confidence.HIGH, v.confidence());
        }

        @Test
        void 即使历史足够执行失败也仍然是ERROR() {
            // 这条顺序最关键：先判执行，再判历史。反过来会让"连不上库"
            // 报成 OBSERVING，用户以为还在攒基线
            Verdict v = VerdictEvaluator.evaluate(null, normalBaseline(), spec(), false,
                    "连不上", BaselineMode.MAD);
            assertEquals(VerdictStatus.ERROR, v.status());
        }

        @Test
        void ERROR不产生指标点() {
            assertFalse(VerdictStatus.ERROR.producesMetricPoint(),
                    "执行失败写 0 进库会让基线里混进 0");
            assertTrue(VerdictStatus.OBSERVING.producesMetricPoint());
            assertTrue(VerdictStatus.SKIP_RECORD_ONLY.producesMetricPoint());
            assertTrue(VerdictStatus.PASS.producesMetricPoint());
        }
    }

    @Nested
    @DisplayName("第二步：历史不足是OBSERVING")
    class NotEnoughHistory {

        @Test
        void 无历史只观察不判定() {
            Baseline none = BaselineCalculator.compute(List.of(), BaselineSpec.defaults(), D0);
            Verdict v = VerdictEvaluator.evaluate(999999.0, none, spec(), false, null,
                    BaselineMode.NONE);
            assertEquals(VerdictStatus.OBSERVING, v.status());
            assertTrue(v.triggeredBy().contains("基线"), "要说明是基线不足：" + v.triggeredBy());
        }

        @Test
        void NAIVE模式下小额变化也只观察() {
            // 1-7 点算出的中心值不可信，宁可不说也不要误报
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(100, D0));
            h.add(MetricPoint.full(100, D0.plusDays(1)));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(2));
            Verdict v = VerdictEvaluator.evaluate(110.0, naive, spec(), false, null,
                    BaselineMode.NAIVE);
            assertEquals(VerdictStatus.OBSERVING, v.status());
        }
    }

    @Nested
    @DisplayName("第三步：采样低比率不判定")
    class SamplingSkip {

        @Test
        void 采样模式下真实值低于可判定下限时记为跳过() {
            // ADR-0003 风险 2：真值 0.3%，1% 采样下随机波动就能让它跳来跳去
            Verdict v = VerdictEvaluator.evaluate(0.003, normalBaseline(),
                    DetectionSpec.ratioUpper(), true, null, BaselineMode.MAD);
            assertEquals(VerdictStatus.SKIP_RECORD_ONLY, v.status(),
                    "报 PASS 是错的（可能真有少量空值没人管），报 FAIL 也是错的（可能是噪声）");
            assertTrue(v.triggeredBy().contains("采样"), v.triggeredBy());
        }

        @Test
        void 全量模式下同样的低比率照常判定() {
            Verdict v = VerdictEvaluator.evaluate(0.003, normalBaseline(),
                    DetectionSpec.ratioUpper(), false, null, BaselineMode.MAD);
            assertNotEquals(VerdictStatus.SKIP_RECORD_ONLY, v.status());
        }

        @Test
        void 跳过状态不进告警() {
            assertFalse(VerdictStatus.SKIP_RECORD_ONLY.alerts(), "只记录不告警");
            assertTrue(VerdictStatus.FAIL.alerts());
            assertTrue(VerdictStatus.ERROR.alerts(), "ERROR 也要告警，但措辞是「监控失效」");
            assertFalse(VerdictStatus.PASS.alerts());
            assertFalse(VerdictStatus.OBSERVING.alerts());
            assertTrue(VerdictStatus.WARN.alerts());
        }
    }

    @Nested
    @DisplayName("第四步：固定阈值是业务硬约束")
    class FixedThreshold {

        @Test
        void 固定阈值触发时不看动态基线() {
            // 空值率必须为 0：平时也常有 0.1% 空值时，动态基线会说"这很正常"，
            // 但业务硬约束说不行
            DetectionSpec s = DetectionSpec.ratioUpper().withFixedUpper(0.001);
            Verdict v = VerdictEvaluator.evaluate(0.002, normalBaseline(), s, false, null,
                    BaselineMode.MAD);
            assertEquals(VerdictStatus.FAIL, v.status());
            assertTrue(v.triggeredBy().contains("硬约束"),
                    "固定阈值在前，triggeredBy 必须指出是它：" + v.triggeredBy());
        }

        @Test
        void 固定阈值未触发时继续看动态基线() {
            // 上限 1000，当前 500 没超；但 z 远超 3，应由动态基线报出
            DetectionSpec s = DetectionSpec.ratioUpper().withFixedUpper(1000.0);
            Verdict v = VerdictEvaluator.evaluate(500.0, normalBaseline(), s, false, null,
                    BaselineMode.MAD);
            assertEquals(VerdictStatus.FAIL, v.status());
            assertFalse(v.triggeredBy().contains("硬约束"),
                    "没触发固定阈值就该由 z 触发：" + v.triggeredBy());
            assertTrue(v.triggeredBy().contains("z"), v.triggeredBy());
        }
    }

    @Nested
    @DisplayName("第五步：动态基线 z")
    class DynamicZ {

        @Test
        void 超过三倍σ判FAIL() {
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            Verdict v = VerdictEvaluator.evaluate(110.0, b, spec(), false, null, BaselineMode.MAD);
            assertEquals(VerdictStatus.FAIL, v.status());
            assertEquals(10.0, v.score(), 1e-9);
            assertEquals("z", v.scoreKind());
            assertTrue(v.triggeredBy().contains("z"), v.triggeredBy());
        }

        @Test
        void 介于两三倍σ之间判WARN() {
            Baseline b = baseline(100, 1, 10, Confidence.MEDIUM);
            assertEquals(VerdictStatus.WARN, VerdictEvaluator.evaluate(102.5, b, spec(), false,
                    null, BaselineMode.MAD).status());
        }

        @Test
        void 三倍σ以内判PASS() {
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            assertEquals(VerdictStatus.PASS, VerdictEvaluator.evaluate(101.0, b, spec(), false,
                    null, BaselineMode.MAD).status());
        }

        @Test
        void 偏离度是业务能看懂的方向与比例() {
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            Verdict v = VerdictEvaluator.evaluate(62.0, b, spec(), false, null, BaselineMode.MAD);
            // -38% 是业务语言；z=-38 是统计语言。两个都要给（feasibility §3.3）
            assertEquals(-0.38, v.deviation(), 1e-9);
            assertEquals("z", v.scoreKind());
            assertTrue(v.score() > 30);
        }

        @Test
        void 方向单侧时反向偏离不算异常() {
            // 行数只关心下跌。涨了 10 倍不该告警——那可能是促销，不是故障
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            assertEquals(VerdictStatus.PASS, VerdictEvaluator.evaluate(500.0, b,
                    DetectionSpec.countLower(), false, null, BaselineMode.MAD).status(),
                    "countLower 只关心下跌");
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(50.0, b,
                    DetectionSpec.countLower(), false, null, BaselineMode.MAD).status());
        }
    }

    @Nested
    @DisplayName("采样模式的阈值放宽（§5.3）")
    class SamplingRelaxation {

        @Test
        void 计数类采样时z阈值提到四() {
            Baseline b = baseline(100, 1, 10, Confidence.MEDIUM);
            // z=3.5、偏离 3.5%：全量判 FAIL；采样下 z 阈值 4 且要求偏离 > 5%，不判
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(103.5, b, spec(), false,
                    null, BaselineMode.MAD).status());
            assertEquals(VerdictStatus.PASS, VerdictEvaluator.evaluate(103.5, b, spec(), true,
                    null, BaselineMode.MAD).status());
        }

        @Test
        void 计数类采样时还要求偏离超过百分之五() {
            // z=4.5 过得了 z 阈值，但偏离只有 4.5% < 5%，采样下不判
            Baseline b = baseline(100, 1, 10, Confidence.MEDIUM);
            Verdict v = VerdictEvaluator.evaluate(104.5, b, spec(), true, null, BaselineMode.MAD);
            assertEquals(VerdictStatus.PASS, v.status(),
                    "采样下 4.5% 的偏离在噪声范围内：z=" + v.score());
        }

        @Test
        void 聚合类采样时z阈值三点五() {
            Baseline b = baseline(100, 1, 10, Confidence.MEDIUM);
            // z=4.0 ≥ 采样阈值 3.5 → FAIL
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(104.0, b,
                    DetectionSpec.aggregate(), true, null, BaselineMode.MAD).status());
            // 采样 WARN 阈值 = 2.5 × (3.5/3) ≈ 2.917。z=3.4 < 3.5 不判 FAIL，但过 WARN → WARN
            assertEquals(VerdictStatus.WARN, VerdictEvaluator.evaluate(103.4, b,
                    DetectionSpec.aggregate(), true, null, BaselineMode.MAD).status());
            // z=2.5 连抬高后的 WARN 阈值都没到 → PASS
            assertEquals(VerdictStatus.PASS, VerdictEvaluator.evaluate(102.5, b,
                    DetectionSpec.aggregate(), true, null, BaselineMode.MAD).status());
        }

        @Test
        void 全量模式下不放开偏离要求() {
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            // z=3.5、偏离 3.5%：全量下超出阈值 3 就该报
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(103.5, b, spec(), false,
                    null, BaselineMode.MAD).status());
        }

        @Test
        void 采样下WARN阈值同步抬高不会比FAIL更易触发() {
            // 用比率类：它的采样容差是"阈值抬高"，没有计数类那道 5% 偏离闸门，
            // 因此 WARN 区间真实存在
            Baseline b = baseline(0.02, 0.0005, 10, Confidence.MEDIUM);
            // 采样 WARN = 2.5 × (4/3) ≈ 3.33，采样 FAIL = 4
            // z=4.5 → FAIL
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(0.02225, b,
                    DetectionSpec.ratioUpper(), true, null, BaselineMode.MAD).status());
            // z=3.5 → 未过 FAIL 阈值 4，但过了抬高后的 WARN 阈值 3.33
            assertEquals(VerdictStatus.WARN, VerdictEvaluator.evaluate(0.02175, b,
                    DetectionSpec.ratioUpper(), true, null, BaselineMode.MAD).status());
        }

        @Test
        void 采样下计数类因为偏离闸门而不会出现WARN() {
            // 这是 §5.3 两条规则叠加的直接后果，值得显式锁住：
            // 计数类在采样下既要求 z ≥ 4，又要求偏离 > 5%。
            // 而偏离 > 5% 意味着 z > 5（σ 被容差兜底时更甚），
            // 所以 WARN 那一段（3.33–4）永远走不到——要么 PASS，要么 FAIL。
            Baseline b = baseline(100, 1, 10, Confidence.MEDIUM);
            // 偏离 5.5%、z=5.5 → 过两道闸门 → FAIL
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(105.5, b, spec(), true,
                    null, BaselineMode.MAD).status());
            // 偏离 4.5% → 被偏离闸门挡下 → PASS，而不是 WARN
            assertEquals(VerdictStatus.PASS, VerdictEvaluator.evaluate(104.5, b, spec(), true,
                    null, BaselineMode.MAD).status());
        }
    }

    @Nested
    @DisplayName("NAIVE 模式的相对上一期判定（§2.3）")
    class NaiveRelative {

        @Test
        void 大幅变化超过百分之五十也判FAIL() {
            // 1-7 点时有两条路：硬约束 + 相对上期大幅变化
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(1000, D0));
            h.add(MetricPoint.full(1000, D0.plusDays(1)));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(2));
            Verdict v = VerdictEvaluator.evaluate(400.0, naive, spec(), false, null,
                    BaselineMode.NAIVE);
            assertEquals(VerdictStatus.FAIL, v.status(), "跌 60% 在冷启动期也该报");
            assertEquals("ratio", v.scoreKind(), "NAIVE 用比率不是 z");
        }

        @Test
        void 小幅变化在冷启动期只观察() {
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(1000, D0));
            h.add(MetricPoint.full(1000, D0.plusDays(1)));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(2));
            assertEquals(VerdictStatus.OBSERVING, VerdictEvaluator.evaluate(900.0, naive, spec(),
                    false, null, BaselineMode.NAIVE).status(), "跌 10% 在只有 2 个点时不值得报");
        }
    }

    @Nested
    @DisplayName("触发依据必须可复现")
    class TriggeredBy {

        @Test
        void 每条判定都带出到底是哪个规则触发的() {
            Baseline b = baseline(100, 1, 10, Confidence.HIGH);
            String t = VerdictEvaluator.evaluate(110.0, b, spec(), false, null, BaselineMode.MAD)
                    .triggeredBy();
            assertTrue(t.contains("3"), "要给出阈值数字：" + t);
            assertNotNull(VerdictEvaluator.evaluate(100.0, b, spec(), false, null,
                    BaselineMode.MAD).triggeredBy());
        }

        @Test
        void 置信度跟着基线走但采样封顶为中() {
            Baseline high = baseline(100, 1, 20, Confidence.HIGH);
            assertEquals(Confidence.HIGH, VerdictEvaluator.evaluate(100.0, high, spec(), false,
                    null, BaselineMode.MAD).confidence());
            assertEquals(Confidence.MEDIUM, VerdictEvaluator.evaluate(100.0, high, spec(), true,
                    null, BaselineMode.MAD).confidence());
        }
    }

    @Nested
    @DisplayName("冷启动：上一期为 0")
    class ZeroPrevious {

        @Test
        @DisplayName("★ 上期为 0 → 不判定（不把「无定义」当「没变化」）")
        void zeroPreviousIsNotJudged() {
            // 实测踩到：某表 11-26 断数报 FAIL，11-27 仍 0 行时
            // 相对上期算出「+0.0% 未超阈值」→ 第二天静默了。
            // 连续断数比断一天更严重，静默是错的
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(0, D0));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(1));

            Verdict v = VerdictEvaluator.evaluate(0.0, naive, spec(), false, null,
                    BaselineMode.NAIVE);

            assertEquals(VerdictStatus.OBSERVING, v.status(),
                    "算不出变化率时只能观察，不能报 PASS：" + v.triggeredBy());
            assertTrue(v.triggeredBy().contains("无定义"), "要说清为什么没判定：" + v.triggeredBy());
        }

        @Test
        @DisplayName("★ 配了固定下限时，零值由硬约束兜住（排在 NAIVE 之前）")
        void fixedLowerCatchesZero() {
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(0, D0));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(1));

            // 行数检查的固定下限：分区一行都没有就是错
            DetectionSpec withFloor = spec().withFixedBounds(null, 1.0);
            Verdict v = VerdictEvaluator.evaluate(0.0, naive, withFloor, false, null,
                    BaselineMode.NAIVE);

            assertEquals(VerdictStatus.FAIL, v.status(),
                    "硬约束不该被冷启动挡掉：" + v.triggeredBy());
            assertTrue(v.triggeredBy().contains("硬约束"), v.triggeredBy());
        }

        @Test
        @DisplayName("下限写 0 会漏掉零值（严格小于）")
        void lowerBoundZeroMissesZero() {
            // 这是写检查建议时的实测坑：current < lower，写 0 时 0 < 0 为假
            DetectionSpec floorZero = spec().withFixedBounds(null, 0.0);
            Baseline b = baseline(0, 1, 10, Confidence.HIGH);
            Verdict v = VerdictEvaluator.evaluate(0.0, b, floorZero, false, null, BaselineMode.MAD);
            assertNotEquals(VerdictStatus.FAIL, v.status(),
                    "0 作为下限抓不住 0，所以行数下限必须是 1");
        }

        @Test
        @DisplayName("上期非 0 时仍按环比正常判定")
        void nonZeroPreviousStillJudged() {
            List<MetricPoint> h = new ArrayList<>();
            h.add(MetricPoint.full(1000, D0));
            Baseline naive = BaselineCalculator.compute(h, BaselineSpec.defaults(), D0.plusDays(1));
            Verdict v = VerdictEvaluator.evaluate(100.0, naive, spec(), false, null,
                    BaselineMode.NAIVE);
            assertEquals(VerdictStatus.FAIL, v.status(), "下跌 90% 该报：" + v.triggeredBy());
        }
    }

    @Nested
    @DisplayName("延迟上限：冷启动期也要抓住断数")
    class FreshnessCap {

        @Test
        @DisplayName("★ 断数两天 → 硬约束直接 FAIL（不靠历史点）")
        void twoDaysDelayFailsWithoutHistory() {
            // 实测：某表断数两天延迟 172800 秒，冷启动期只显示「基线积累中」，
            // 什么都没报。延迟是断数的第一信号，比行数异常更早
            Baseline none = BaselineCalculator.compute(List.of(), BaselineSpec.defaults(), D0);
            Verdict v = VerdictEvaluator.evaluate(172_800.0, none,
                    DetectionSpec.freshnessUpper(), false, null, BaselineMode.NONE);

            assertEquals(VerdictStatus.FAIL, v.status(), v.triggeredBy());
            assertTrue(v.triggeredBy().contains("超过上限"), v.triggeredBy());
        }

        @Test
        @DisplayName("正常的 1 天延迟不报（日更表的常态）")
        void oneDayDelayPasses() {
            // 日更表在分区右边界当天算出 86400 秒，这是正常的
            Baseline none = BaselineCalculator.compute(List.of(), BaselineSpec.defaults(), D0);
            Verdict v = VerdictEvaluator.evaluate(86_400.0, none,
                    DetectionSpec.freshnessUpper(), false, null, BaselineMode.NONE);
            assertNotEquals(VerdictStatus.FAIL, v.status(),
                    "一天延迟是日更表的常态，报了就天天误报：" + v.triggeredBy());
        }

        @Test
        @DisplayName("1.5 天不报（凌晨跑批时当天分区还没产出）")
        void oneAndHalfDaysPasses() {
            Baseline none = BaselineCalculator.compute(List.of(), BaselineSpec.defaults(), D0);
            Verdict v = VerdictEvaluator.evaluate(1.5 * DetectionSpec.SECONDS_PER_DAY, none,
                    DetectionSpec.freshnessUpper(), false, null, BaselineMode.NONE);
            assertNotEquals(VerdictStatus.FAIL, v.status(), "太紧的上限会误报：" + v.triggeredBy());
        }
    }

    @Nested
    @DisplayName("边界：中心值为零")
    class ZeroCenter {

        @Test
        void 中心为零且当前为零时判PASS而不是除零() {
            Baseline b = baseline(0, 1, 10, Confidence.HIGH);
            Verdict v = VerdictEvaluator.evaluate(0.0, b, spec(), false, null, BaselineMode.MAD);
            assertEquals(VerdictStatus.PASS, v.status());
            assertEquals(0.0, v.deviation(), 1e-9, "deviation 无定义时给 0，z 才是主判据");
        }

        @Test
        void 中心为零而当前非零时靠z判() {
            Baseline b = baseline(0, 1, 10, Confidence.HIGH);
            assertEquals(VerdictStatus.FAIL, VerdictEvaluator.evaluate(5.0, b, spec(), false,
                    null, BaselineMode.MAD).status());
        }
    }
}
