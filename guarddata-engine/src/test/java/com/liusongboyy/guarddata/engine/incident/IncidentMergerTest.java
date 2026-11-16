package com.liusongboyy.guarddata.engine.incident;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 异常 → 事件的合并（需求 F4.2）。
 *
 * <p>判据是「同一张表 + 时间窗内」。这是**没有血缘时的最小血缘**：
 * 同一张表就是同一个事实来源。合并不做的话，一个表的行数异常
 * 加上它的三个列空值率异常会变成四条独立告警，而人一眼就知道
 * 它们是同一件事——四条分开的告警让人以为出了四个问题。
 */
@DisplayName("异常合并")
class IncidentMergerTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 15, 6, 0);
    private static final Duration WINDOW = Duration.ofMinutes(30);

    private static Anomaly anomaly(long id, long tableId, LocalDateTime at) {
        return new Anomaly(id, tableId, 100L, "check-" + id, AnomalySeverity.HIGH, at);
    }

    @Nested
    @DisplayName("合并判据")
    class Criteria {

        @Test
        void 同表时间窗内合并成一个事件() {
            List<Anomaly> anomalies = List.of(
                    anomaly(1, 10, T0),
                    anomaly(2, 10, T0.plusMinutes(10)),
                    anomaly(3, 10, T0.plusMinutes(29)));

            List<IncidentMerger.Group> groups = IncidentMerger.group(anomalies, WINDOW);

            assertEquals(1, groups.size());
            assertEquals(3, groups.get(0).anomalies().size());
            assertEquals(10, groups.get(0).tableId());
        }

        @Test
        void 同表但超出时间窗分成两个事件() {
            // 6:00 的异常与 7:00 的异常是两件事：中间这段时间数据正常过
            List<Anomaly> anomalies = List.of(
                    anomaly(1, 10, T0),
                    anomaly(2, 10, T0.plusMinutes(31)));

            List<IncidentMerger.Group> groups = IncidentMerger.group(anomalies, WINDOW);

            assertEquals(2, groups.size());
        }

        @Test
        void 不同表即使同时也不算同一个事件() {
            // 不同表是不同的事实来源，合并会掩盖"两个系统同时出事"这个信息
            List<Anomaly> anomalies = List.of(
                    anomaly(1, 10, T0),
                    anomaly(2, 20, T0));

            List<IncidentMerger.Group> groups = IncidentMerger.group(anomalies, WINDOW);

            assertEquals(2, groups.size());
        }

        @Test
        void 时间窗按相邻而不是按首尾() {
            // 1、2、3 三点：1→2 相隔 25 分钟、2→3 相隔 25 分钟，
            // 但 1→3 相隔 50 分钟 > 窗口。相邻链式合并应该把它们算作一组
            // （异常在持续，只是每条间隔小于窗口）
            List<Anomaly> anomalies = List.of(
                    anomaly(1, 10, T0),
                    anomaly(2, 10, T0.plusMinutes(25)),
                    anomaly(3, 10, T0.plusMinutes(50)));

            List<IncidentMerger.Group> groups = IncidentMerger.group(anomalies, WINDOW);

            assertEquals(1, groups.size(), "相邻在窗口内即成链，实际 " + groups.size() + " 组");
            assertEquals(3, groups.get(0).anomalies().size());
        }

        @Test
        void 乱序输入按时间排好后合并() {
            // 表 10 有两条（T0 与 T0+10），表 20 有一条（T0+5）。
            // 不同表不合并，所以是 2 组——但表 20 那条夹在中间，
            // 朴素的"相邻同表"扫描会把它切成 3 组
            List<Anomaly> anomalies = List.of(
                    anomaly(2, 10, T0.plusMinutes(10)),
                    anomaly(1, 10, T0),
                    anomaly(3, 20, T0.plusMinutes(5)));

            List<IncidentMerger.Group> groups = IncidentMerger.group(anomalies, WINDOW);

            assertEquals(2, groups.size(), "按表分组后各组内相邻合并；组数应为 2，实际 "
                    + groups.size());
            // 每组内部的异常必须同表
            for (IncidentMerger.Group g : groups) {
                assertTrue(g.anomalies().stream().allMatch(a -> a.tableId() == g.tableId()),
                        "组内混进了别的表的异常");
            }
        }
    }

    @Nested
    @DisplayName("事件属性")
    class GroupProperties {

        @Test
        void 事件的时间窗是组内首尾() {
            List<Anomaly> anomalies = List.of(
                    anomaly(1, 10, T0),
                    anomaly(2, 10, T0.plusMinutes(20)));

            IncidentMerger.Group g = IncidentMerger.group(anomalies, WINDOW).get(0);

            assertEquals(T0, g.from());
            assertEquals(T0.plusMinutes(20), g.to());
        }

        @Test
        void 单条异常的事件首尾相同() {
            IncidentMerger.Group g = IncidentMerger.group(
                    List.of(anomaly(1, 10, T0)), WINDOW).get(0);
            assertEquals(g.from(), g.to());
        }

        @Test
        void 事件严重度按组内最高加数量() {
            Anomaly high = new Anomaly(1, 10, 100L, "c1", AnomalySeverity.HIGH, T0);
            Anomaly med1 = new Anomaly(2, 10, 101L, "c2", AnomalySeverity.MEDIUM, T0.plusMinutes(5));
            Anomaly med2 = new Anomaly(3, 10, 102L, "c3", AnomalySeverity.MEDIUM, T0.plusMinutes(9));

            IncidentMerger.Group g = IncidentMerger.group(List.of(high, med1, med2), WINDOW).get(0);

            assertEquals(IncidentSeverity.HIGH, g.severity());
        }

        @Test
        void 三个中等级异常合并不需要高等级也升为HIGH() {
            List<Anomaly> allMedium = List.of(
                    new Anomaly(1, 10, 100L, "c1", AnomalySeverity.MEDIUM, T0),
                    new Anomaly(2, 10, 101L, "c2", AnomalySeverity.MEDIUM, T0.plusMinutes(5)),
                    new Anomaly(3, 10, 102L, "c3", AnomalySeverity.MEDIUM, T0.plusMinutes(10)));

            IncidentMerger.Group g = IncidentMerger.group(allMedium, WINDOW).get(0);

            assertEquals(IncidentSeverity.HIGH, g.severity());
        }
    }

    @Nested
    @DisplayName("输入契约")
    class InputContract {

        @Test
        void 空列表返回空分组() {
            assertTrue(IncidentMerger.group(List.of(), WINDOW).isEmpty());
            assertTrue(IncidentMerger.group(null, WINDOW).isEmpty());
        }

        @Test
        void 窗口为零或负直接拒绝() {
            // 零窗口会让"每条异常各成一个事件"，与不合并等价——
            // 而调用方以为自己配了合并
            assertThrows(IllegalArgumentException.class,
                    () -> IncidentMerger.group(List.of(anomaly(1, 10, T0)), Duration.ZERO));
            assertThrows(IllegalArgumentException.class,
                    () -> IncidentMerger.group(List.of(anomaly(1, 10, T0)), Duration.ofMinutes(-1)));
        }

        @Test
        void 同表同时间多条都保留() {
            // 同一时刻不同检查各报一条：这不是重复，是"这个时间点多个指标一起坏了"
            List<Anomaly> anomalies = List.of(anomaly(1, 10, T0), anomaly(2, 10, T0));
            IncidentMerger.Group g = IncidentMerger.group(anomalies, WINDOW).get(0);
            assertEquals(2, g.anomalies().size());
        }
    }
}
