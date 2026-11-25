package com.liusongboyy.guarddata.engine.attribution;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * L3 时间定位：找出**异常从哪天开始**。**纯函数。**
 *
 * <h2>为什么需要它</h2>
 *
 * <p>「华东降了 82%」回答了"哪里"，没回答"从哪天起"。
 * 而这两个信息一起才是可行动的：知道从 11-13 起，才能去想
 * "11-13 那天发生了什么"（发版、活动结束、上游停写）。
 *
 * <h2>怎么做：往前扫，找最早的连续偏离</h2>
 *
 * <p>给一段历史指标值 + 一段基线区间，从异常日**往前**走，
 * 直到遇到连续 N 天都在基带内为止。那之后的第一个偏离日就是起点。
 *
 * <h2>为什么要求"连续 N 天"而不是"第一个偏离点"</h2>
 *
 * <p>单个点在基带外是**正常的**（3σ 意味着约 0.3% 的点本来就会越界）。
 * 只取第一个越界点会把一次偶发波动报成"异常起点"，而那个日期
 * 在业务上什么都没发生——人查半天，最后发现是噪声。
 *
 * <h2>为什么往前扫而不是从头扫</h2>
 *
 * <p>从最早的历史点开始找"第一个偏离"会找到**上一次**的异常，
 * 而我们要的是**这一次**的起点。所以从异常日往前，遇到连续正常就停。
 */
public final class OnsetFinder {

    /** 连续多少个正常点算"之前的正常期"。3 天足够区分噪声与真实恢复。 */
    public static final int STABLE_RUN = 3;

    private OnsetFinder() {
    }

    /**
     * 一个时间点上的值与当时的基带。
     *
     * @param lower 基带下界；null 表示那天没有可用基线（历史不足）
     * @param upper 基带上界
     */
    public record Point(LocalDate day, double value, Double lower, Double upper) {
        public boolean hasBand() {
            return lower != null && upper != null;
        }

        public boolean outOfBand() {
            return hasBand() && (value < lower || value > upper);
        }
    }

    /** 时间定位的结果。 */
    public record Result(
            /** 异常起点；找不到时为 null */
            LocalDate onset,
            /** 起点那天的值 */
            Double onsetValue,
            /** 从起点到异常日持续几天（含两端）；找不到时为 0 */
            int durationDays,
            /** 共检查了多少个点 */
            int scanned,
            /** 为什么定不出起点；成功时为 null */
            String skipReason,
            List<Finding> findings
    ) {
        static Result skip(String reason, int scanned) {
            return new Result(null, null, 0, scanned, reason, List.of());
        }
    }

    /**
     * 找异常起点。
     *
     * @param series 指标点，**按时间升序**。最后一个应当是异常日
     */
    public static Result find(List<Point> series) {
        if (series == null || series.isEmpty()) {
            return Result.skip("没有指标点，无法定位起始时间", 0);
        }

        // 按日期归一：同一天可能有多个点（补跑），取最后一个
        TreeMap<LocalDate, Point> byDay = new TreeMap<>();
        for (Point p : series) {
            byDay.put(p.day(), p);
        }
        List<Point> days = new ArrayList<>(byDay.values());

        // 从末尾往前，跳过连续偏离的点，直到遇到 STABLE_RUN 个正常点
        int i = days.size() - 1;
        int stable = 0;
        LocalDate onset = null;
        Double onsetValue = null;

        while (i >= 0) {
            Point p = days.get(i);
            if (!p.hasBand()) {
                // 基带缺失（历史不足）：**不能当作正常**。
                // 继续往前找，但记下"这一段无法判定"
                i--;
                continue;
            }
            if (p.outOfBand()) {
                // 偏离：重置正常计数，并把它记为当前的候选起点
                stable = 0;
                onset = p.day();
                onsetValue = p.value();
            } else {
                stable++;
                if (stable >= STABLE_RUN) {
                    // 连续正常足够长：之前的都算正常期，起点就是最后一次偏离
                    break;
                }
            }
            i--;
        }

        if (onset == null) {
            return Result.skip("窗口内没有点超出基带——可能与基线参数不一致，"
                    + "或异常在窗口之前就开始了", days.size());
        }

        LocalDate lastDay = days.get(days.size() - 1).day();
        int duration = (int) (lastDay.toEpochDay() - onset.toEpochDay()) + 1;

        // 起点在最早的历史点：说明异常可能在窗口之前就开始了，
        // 报"从最早的历史点起"会让人以为那才是真正的起点
        boolean truncated = days.get(0).day().equals(onset);

        Finding.Builder b = Finding.builder(Finding.Layer.L3,
                        "异常自 %s 起，到 %s 已持续 %d 天".formatted(onset, lastDay, duration))
                .evidence("起始日期", onset.toString())
                .evidence("持续天数", duration)
                .evidence("起点值", fmt(onsetValue))
                .source("基线追溯（窗口内 %d 个点）".formatted(days.size()));

        if (truncated) {
            b.evidence("注意", "起点落在窗口最早处，真正的起点可能更早");
        }

        return new Result(onset, onsetValue, duration, days.size(), null, List.of(b.build()));
    }

    /** 把一堆 (日期, 值, 基带) 排序后再找。调用方不必自己排。 */
    public static Result find(Map<LocalDate, Point> points) {
        if (points == null) {
            return Result.skip("没有指标点，无法定位起始时间", 0);
        }
        return find(new ArrayList<>(points.values()));
    }

    private static String fmt(Double v) {
        if (v == null || !Double.isFinite(v)) {
            return "-";
        }
        return Math.abs(v - Math.rint(v)) < 1e-9
                ? String.format(java.util.Locale.ROOT, "%.0f", v)
                : String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
