package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 基线计算。
 *
 * <p>锁住的是 feasibility §2.2 的三个「必须」与 §2.3 的降级阶梯。
 * 三者都是「算错了不报错、只是结论错」的那一类，所以每条都要有断言。
 *
 * <p>日期基准：2026-11-15 是**星期日**（isoweekday=7）。
 */
@DisplayName("基线计算")
class BaselineCalculatorTest {

    private static final LocalDateTime D0 = LocalDateTime.of(2026, 11, 15, 0, 0);

    private static MetricPoint p(double v, int dayOffset) {
        return MetricPoint.full(v, D0.plusDays(dayOffset));
    }

    private static List<MetricPoint> series(double... values) {
        List<MetricPoint> out = new ArrayList<>(values.length);
        for (int i = 0; i < values.length; i++) {
            out.add(p(values[i], i));
        }
        return out;
    }

    private static BaselineSpec spec() {
        return BaselineSpec.defaults();
    }

    /** 每日 28 点，值由星期几决定：周一 1000、周六 5000、其余 3000。 */
    private static List<MetricPoint> fourWeeksByWeekday() {
        List<MetricPoint> out = new ArrayList<>(28);
        for (int i = 0; i < 28; i++) {
            LocalDate d = D0.toLocalDate().plusDays(i);
            double v = switch (d.getDayOfWeek()) {
                case MONDAY -> 1000;
                case SATURDAY -> 5000;
                default -> 3000;
            };
            out.add(p(v, i));
        }
        return out;
    }

    @Nested
    @DisplayName("降级阶梯（历史点数决定模式）")
    class Degradation {

        @Test
        void 零历史只记录不判定() {
            Baseline b = BaselineCalculator.compute(List.of(), spec(), D0);
            assertEquals(BaselineMode.NONE, b.mode());
            assertEquals(0, b.historySize());
            assertFalse(b.judgeable(), "NONE 模式下没有基线可判");
            // center 必须是 NaN 而不是 0——0 会被 UI 画成一条实线，看起来像"正常"
            assertTrue(Double.isNaN(b.center()), "无历史时 center 必须是 NaN，实际 " + b.center());
            assertTrue(b.note().contains("积累"), "note 要能直接显示给用户：" + b.note());
        }

        @Test
        void 一到七点用上一期值不做z判定() {
            Baseline b = BaselineCalculator.compute(series(100, 110, 120), spec(), D0.plusDays(3));
            assertEquals(BaselineMode.NAIVE, b.mode());
            assertEquals(120.0, b.center(), 1e-9, "NAIVE 取时间上最后一点");
            assertFalse(b.judgeable(), "3 个点算出的 σ 不可信，用它判 z 会天天误报");
            assertEquals(Confidence.LOW, b.confidence());
        }

        @Test
        void 八点起用全局MAD() {
            Baseline b = BaselineCalculator.compute(
                    series(100, 101, 102, 103, 104, 105, 106, 107), spec(), D0.plusDays(8));
            assertEquals(BaselineMode.MAD, b.mode());
            assertTrue(b.judgeable());
            assertFalse(b.bucketed());
            assertEquals(8, b.historySize());
        }

        @Test
        void 满二十八个点才分桶() {
            Baseline b = BaselineCalculator.compute(fourWeeksByWeekday(), spec(), D0.plusDays(28));
            assertEquals(BaselineMode.SEASONAL_MAD, b.mode());
            assertTrue(b.bucketed());
            assertEquals(4, b.historySize(), "分桶后参与计算的是该星期几桶内的点数");
        }

        @Test
        void 二十点不满两周周期所以用全局MAD() {
            double[] v = new double[20];
            for (int i = 0; i < 20; i++) {
                v[i] = 100;
            }
            Baseline b = BaselineCalculator.compute(series(v), spec(), D0.plusDays(20));
            assertEquals(BaselineMode.MAD, b.mode());
            assertFalse(b.bucketed(), "点不够时不许分桶，否则桶内只有 2-3 点");
        }

        @Test
        void 目标桶内点数不足时退回全局MAD而不是硬算() {
            // 30 天里挖掉两个星期五，剩下 28 点（够分桶门槛），
            // 但星期五桶内只剩 2 点，低于 minBucketSize=4
            List<MetricPoint> history = new ArrayList<>(30);
            for (int i = 0; i < 30; i++) {
                LocalDate d = D0.toLocalDate().plusDays(i);
                if (d.getDayOfWeek() == java.time.DayOfWeek.FRIDAY && i != 5 && i != 26) {
                    continue;
                }
                history.add(p(3000 + (i % 5), i));
            }
            assertEquals(28, history.size(), "构造前提：恰好 28 点");
            // 目标 D0+33 是星期五，桶内只有 2 点
            Baseline b = BaselineCalculator.compute(history, spec(), D0.plusDays(33));
            assertEquals(BaselineMode.MAD, b.mode(), "桶内只有 2 点时不能拿它算 median/MAD");
            assertFalse(b.bucketed());
            assertEquals(28, b.historySize());
        }
    }

    @Nested
    @DisplayName("MAD = 0 的兜底必须显式")
    class ZeroMad {

        @Test
        void 完全稳定序列用中位数的千分之五() {
            double[] v = new double[10];
            for (int i = 0; i < 10; i++) {
                v[i] = 100000;
            }
            Baseline b = BaselineCalculator.compute(series(v), spec(), D0.plusDays(10));
            assertEquals(BaselineMode.MAD, b.mode());
            assertTrue(b.sigma() > 0, "σ 不能是 0，否则 z 计算除零");
            assertTrue(b.toleranceApplied(), "必须标记「用了兜底」，UI 要显示出来");
            assertEquals(500.0, b.sigma(), 1e-6, "100000 × 0.5%");
            assertTrue(b.note().contains("零波动"), "note 要说明用了最小容差：" + b.note());
        }

        @Test
        void 比率类的绝对下限按量纲收口() {
            // 历史空值率恒为 0（MAD=0）。按计数类的 1.0 下限，容差会覆盖整个
            // 0~1 区间——14% 的空值率也会判 PASS，而症状是"这条检查从来不报"
            double[] v = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
            BaselineSpec defaults = new BaselineSpec(
                    BaselineMode.AUTO, 0.005, 1.0, Seasonality.NONE, 8, 4, null);

            Baseline countLike = BaselineCalculator.compute(series(v), defaults, D0.plusDays(12));
            Baseline ratioLike = BaselineCalculator.compute(series(v),
                    defaults.forKind(MetricKind.RATIO), D0.plusDays(12));

            assertEquals(1.0, countLike.sigma(), 1e-9,
                    "不区分量纲时下限就是 1.0，覆盖整个 0~1 区间");
            assertEquals(BaselineSpec.RATIO_ABSOLUTE_FLOOR, ratioLike.sigma(), 1e-12,
                    "比率类必须收到 0.5 个百分点，否则 14% 会判 PASS");
            assertTrue(ratioLike.toleranceApplied(), "仍要标记用了兜底");
        }

        @Test
        void 中心值很小时落到绝对容差下限() {
            // 中心值 0 时相对容差也是 0，必须有绝对下限兜底，否则仍然除零
            double[] v = {0, 0, 0, 0, 0, 0, 0, 0};
            BaselineSpec s = new BaselineSpec(
                    BaselineMode.AUTO, 0.005, 1.0, Seasonality.NONE, 8, 4, null);
            Baseline b = BaselineCalculator.compute(series(v), s, D0.plusDays(8));
            assertEquals(1.0, b.sigma(), 1e-9, "相对容差乘 0 仍是 0，必须落到绝对下限");
            assertTrue(b.toleranceApplied());
        }

        @Test
        void 容差是配置项而不是算法里的字面量() {
            BaselineSpec d = BaselineSpec.defaults();
            assertEquals(0.005, d.minRelativeTolerance(), 1e-12);
            assertEquals(1.0, d.absoluteFloor(), 1e-12);
        }
    }

    @Nested
    @DisplayName("稳健性：离群值不能污染基线")
    class Robustness {

        @Test
        void 一个十万倍的离群值不会抬高σ() {
            // masking effect：普通 z-score 用 mean+std，一个离群值把 σ 抬高，
            // 后续真正的异常就再也过不了阈值
            double[] normal = {100, 101, 99, 100, 102, 98, 100, 101};
            double[] withOutlier = {100, 101, 99, 100, 102, 98, 100, 100000};

            Baseline b1 = BaselineCalculator.compute(series(normal), spec(), D0.plusDays(8));
            Baseline b2 = BaselineCalculator.compute(series(withOutlier), spec(), D0.plusDays(8));

            assertEquals(b1.sigma(), b2.sigma(), b1.sigma() * 0.15 + 1e-9,
                    "10 万倍离群值不该让 σ 变动超过 15%");
            assertEquals(100.0, b2.center(), 5.0, "median 基本不动");
        }

        @Test
        void 四成数据是离群值时中位数仍然稳() {
            // MAD 的崩溃点约 50%，远高于均值/标准差的 0%
            double[] v = {100, 100, 100, 100, 100, 999999, 999999, 999999, 999999};
            Baseline b = BaselineCalculator.compute(series(v), spec(), D0.plusDays(9));
            assertEquals(100.0, b.center(), 1e-9, "9 个点里 4 个离群，中位数仍在正常区间");
        }
    }

    @Nested
    @DisplayName("分桶")
    class Bucketing {

        @Test
        void 周几之间天然不同不能共用全局基线() {
            // 目标 D0+29 是星期一。全局中位数是 3000，
            // 分桶后星期一（1000）必须跟自己比，不是跟 3000 比
            Baseline b = BaselineCalculator.compute(fourWeeksByWeekday(), spec(), D0.plusDays(29));
            assertTrue(b.bucketed());

            assertEquals(1000.0, b.center(), 1e-9,
                    "星期一该跟星期一比，不是跟全局中位数 3000 比");
        }

        @Test
        void 桶键是星期几一到七() {
            Baseline b = BaselineCalculator.compute(fourWeeksByWeekday(), spec(), D0.plusDays(28));
            assertEquals(7, b.bucketKey(), "D0+28 与 D0 同为星期日");
            assertEquals(1000.0,
                    BaselineCalculator.compute(fourWeeksByWeekday(), spec(), D0.plusDays(29)).center(),
                    1e-9, "D0+29 是星期一");
        }
    }

    @Nested
    @DisplayName("采样：只拿同比例的历史点算基线")
    class Sampling {

        @Test
        void 全量当期不拿采样历史算基线() {
            // ADR-0003 风险 1：COUNT(DISTINCT) 在采样下系统性偏低
            List<MetricPoint> history = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                history.add(MetricPoint.full(100 + i, D0.plusDays(i)));
            }
            for (int i = 0; i < 4; i++) {
                history.add(new MetricPoint(1.0, D0.plusDays(8 + i), true, 0.01));
            }
            Baseline b = BaselineCalculator.compute(history, spec(), D0.plusDays(12));

            assertEquals(8, b.historySize(), "采样点必须被过滤掉，只剩 8 个全量点");
            assertTrue(b.center() > 50, "中心值应接近 100 而不是被采样点拉到 1，实际 " + b.center());
        }

        @Test
        void 采样当期只用比例相近的历史() {
            List<MetricPoint> history = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                history.add(new MetricPoint(10.0 + i, D0.plusDays(i), true, 0.01));
            }
            for (int i = 0; i < 8; i++) {
                history.add(new MetricPoint(500.0 + i, D0.plusDays(8 + i), true, 0.5));
            }
            BaselineSpec s = new BaselineSpec(
                    BaselineMode.AUTO, 0.005, 1.0, Seasonality.NONE, 8, 4, 0.01);
            Baseline b = BaselineCalculator.compute(history, s, D0.plusDays(16));

            assertEquals(8, b.historySize(), "只取 ±0.1 比例内的点");
            assertTrue(b.center() < 50, "中心值应接近 10，实际 " + b.center());
        }

        @Test
        void 采样基线置信度封顶为中() {
            List<MetricPoint> history = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                history.add(new MetricPoint(10.0 + i, D0.plusDays(i), true, 0.01));
            }
            // 当期也是采样，才能拿到这批历史（否则按全量当期过滤掉，历史为空）
            Baseline b = BaselineCalculator.compute(
                    history, spec().withSampleRatio(0.01), D0.plusDays(20));
            // 20 点本该是 HIGH（≥14），采样封顶 MEDIUM（需求 §5.3）
            assertEquals(Confidence.MEDIUM, b.confidence(),
                    "采样 → 最高 MEDIUM，否则告警会走实时推送");
        }

        @Test
        void 全量当期遇到只有采样历史时历史为空() {
            // 这条锁住过滤方向：拿全量历史去比采样当期（或反过来）是系统性偏差，
            // 宁可报"历史不足"也不许混着算
            List<MetricPoint> history = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                history.add(new MetricPoint(10.0 + i, D0.plusDays(i), true, 0.01));
            }
            Baseline b = BaselineCalculator.compute(history, spec(), D0.plusDays(20));
            assertEquals(BaselineMode.NONE, b.mode());
            assertEquals(0, b.historySize());
        }
    }

    @Nested
    @DisplayName("置信度")
    class ConfidenceLevels {

        @Test
        void 十四点以上非采样为HIGH() {
            double[] v = new double[14];
            for (int i = 0; i < 14; i++) {
                v[i] = 100 + (i % 5);
            }
            assertEquals(Confidence.HIGH,
                    BaselineCalculator.compute(series(v), spec(), D0.plusDays(14)).confidence());
        }

        @Test
        void 八到十三点为MEDIUM() {
            double[] v = new double[10];
            for (int i = 0; i < 10; i++) {
                v[i] = 100 + (i % 5);
            }
            assertEquals(Confidence.MEDIUM,
                    BaselineCalculator.compute(series(v), spec(), D0.plusDays(10)).confidence());
        }

        @Test
        void 七点以下为LOW() {
            assertEquals(Confidence.LOW,
                    BaselineCalculator.compute(series(100, 101, 102), spec(), D0.plusDays(3))
                            .confidence());
        }
    }

    @Nested
    @DisplayName("固定阈值模式")
    class Fixed {

        @Test
        void 固定阈值不算基线但可判定() {
            // 业务硬约束（空值率必须为 0）不需要历史
            BaselineSpec s = new BaselineSpec(
                    BaselineMode.FIXED, 0.005, 1.0, Seasonality.NONE, 8, 4, null);
            Baseline b = BaselineCalculator.compute(List.of(), s, D0);
            assertEquals(BaselineMode.FIXED, b.mode());
            assertTrue(b.judgeable());
            assertEquals(0, b.historySize());
        }
    }

    @Nested
    @DisplayName("输入契约")
    class InputContract {

        @Test
        void 历史乱序输入按时间取最后一点() {
            List<MetricPoint> shuffled = List.of(p(120, 2), p(100, 0), p(110, 1));
            Baseline b = BaselineCalculator.compute(shuffled, spec(), D0.plusDays(3));
            assertEquals(120.0, b.center(), 1e-9, "NAIVE 取时间上最后一点，不是列表末位");
        }

        @Test
        void 目标时间点本身不能进入历史() {
            // 历史里混入当期点等于让它给自己算基线，异常永远发现不了
            List<MetricPoint> history = new ArrayList<>(series(
                    100, 100, 100, 100, 100, 100, 100, 100));
            history.add(p(999999, 8));
            Baseline b = BaselineCalculator.compute(history, spec(), D0.plusDays(8));
            assertTrue(b.center() < 200, "当期点必须被排除，实际 center=" + b.center());
        }

        @Test
        void 未来时间点也不能进入历史() {
            // 补跑历史分区时，库里可能有比目标时间更晚的点。
            // 拿未来算基线是穿越，会让"昨天没报异常"变成"昨天按今天的数据判过"
            List<MetricPoint> history = new ArrayList<>(series(
                    100, 100, 100, 100, 100, 100, 100, 100));
            history.add(p(999999, 30));
            Baseline b = BaselineCalculator.compute(history, spec(), D0.plusDays(8));
            assertEquals(8, b.historySize());
            assertTrue(b.center() < 200, "未来点必须被排除，实际 center=" + b.center());
        }

        @Test
        void 空参数直接拒绝而不是返回无历史() {
            // 返回 NONE 会把调用方的 bug 伪装成"历史不足"，症状是永远 OBSERVING
            assertThrows(IllegalArgumentException.class,
                    () -> BaselineCalculator.compute(null, spec(), D0));
            assertThrows(IllegalArgumentException.class,
                    () -> BaselineCalculator.compute(List.of(), null, D0));
            assertThrows(IllegalArgumentException.class,
                    () -> BaselineCalculator.compute(List.of(), spec(), null));
        }
    }

    @Nested
    @DisplayName("给 UI 的一行说明")
    class Describe {

        @Test
        @DisplayName("★ 无历史时带分母（验收 A7 的「积累基线中 (0/8)」）")
        void noneShowsDenominator() {
            Baseline b = BaselineCalculator.compute(List.of(), spec(), D0);
            assertTrue(b.describe().contains("/" + spec().minHistoryForMad()),
                    "没有分母，用户不知道还要等多久：" + b.describe());
        }

        @Test
        @DisplayName("★ NAIVE 带分母，且不出现 ± 空值")
        void naiveKeepsDenominatorAndHidesSigma() {
            // 实测踩到：历史点从 0 涨到 1 后文案退化成「中心 2484 ± -（1 个历史点）」，
            // 看起来像算错，而它其实在说"还不够点做 MAD"
            Baseline b = BaselineCalculator.compute(
                    series(100, 100), spec(), D0.plusDays(2));
            assertEquals(BaselineMode.NAIVE, b.mode(), "前置条件：" + b.describe());

            String d = b.describe();
            assertFalse(d.contains("±"), "NAIVE 没有可信的 σ，不该显示 ±：" + d);
            assertTrue(d.contains("/" + spec().minHistoryForMad()),
                    "要给出还差多少：" + d);
        }

        @Test
        @DisplayName("MAD 模式下正常显示中心与 σ")
        void madShowsCenterAndSigma() {
            Baseline b = BaselineCalculator.compute(
                    series(100, 102, 98, 101, 99, 100, 101, 99, 100, 98),
                    spec(), D0.plusDays(10));
            String d = b.describe();
            assertTrue(d.contains("中心"), d);
            assertTrue(d.contains("±"), d);
            assertFalse(d.contains("± -"), "不该出现空 σ：" + d);
        }
    }
}
