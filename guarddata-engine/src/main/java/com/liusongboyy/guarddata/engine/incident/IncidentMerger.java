package com.liusongboyy.guarddata.engine.incident;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 异常 → 事件合并（需求 F4.2）。**纯函数。**
 *
 * <h2>判据：「同一张表 + 时间窗内」</h2>
 *
 * <p>这是**没有血缘时的最小血缘**：同一张表就是同一个事实来源。
 * 合并不做的话，一个表的行数异常加上三个列的空值率异常会变成四条独立告警，
 * 而人一眼就知道它们是同一件事——四条分开的告警让人以为出了四个问题。
 *
 * <h2>为什么相邻链式合并</h2>
 *
 * <p>异常持续 6 小时、每 30 分钟报一次时，首尾相隔 6 小时。
 * 若按"首尾差 < 窗口"判，它会被切成十几个事件——而它们是同一个未解决的问题。
 * 所以判据是**相邻两条之间**的间隔，形成链。
 *
 * <h2>为什么不同表不合并</h2>
 *
 * <p>不同表是不同的事实来源。合并会掩盖"两个系统同时出事"这个信息——
 * 而那大概率是上游同一件事造成的，值得分开看。
 * （跨表关联是归因 L4 的事，不是事件合并的事。）
 */
public final class IncidentMerger {

    private IncidentMerger() {
    }

    /**
     * 一组异常：将来的一个事件。
     *
     * @param tableId   所属表
     * @param anomalies 组内异常
     * @param from      组内最早的异常时间
     * @param to        组内最晚的异常时间
     * @param severity  合并后的严重度
     */
    public record Group(
            long tableId,
            List<Anomaly> anomalies,
            LocalDateTime from,
            LocalDateTime to,
            IncidentSeverity severity
    ) {

        public Group {
            anomalies = anomalies == null ? List.of() : List.copyOf(anomalies);
        }
    }

    /**
     * 分组。
     *
     * @param anomalies 待合并的异常（**可以乱序**，方法内部按时间排好）
     * @param window    合并时间窗。&lt;= 0 时拒绝——
     *                  零窗口等价于不合并，而调用方会以为自己配了合并
     * @return 分组，按每组最早时间升序
     * @throws IllegalArgumentException 窗口为负或零
     */
    public static List<Group> group(List<Anomaly> anomalies, Duration window) {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException(
                    "合并时间窗必须为正：" + window + "。零窗口等价于不合并");
        }
        if (anomalies == null || anomalies.isEmpty()) {
            return List.of();
        }

        // **先按表分组，再各自链式合并。**
        //
        // 不能只按时间全局扫一遍：表 A 的异常 T0、表 B 的异常 T0+5、
        // 表 A 的异常 T0+10 在全局序列里是 A, B, A —— 一张别的表的异常
        // 会把 A 的那条链从中打断，于是同一个表的两条异常被拆成两组，
        // 平白多出一个事件。
        Map<Long, List<Anomaly>> byTable = new LinkedHashMap<>();
        for (Anomaly a : anomalies) {
            byTable.computeIfAbsent(a.tableId(), k -> new ArrayList<>()).add(a);
        }

        List<Group> out = new ArrayList<>();
        for (Map.Entry<Long, List<Anomaly>> e : byTable.entrySet()) {
            List<Anomaly> sorted = new ArrayList<>(e.getValue());
            sorted.sort(Comparator.comparing(Anomaly::at));
            out.addAll(chain(sorted, window));
        }
        // 输出按每组起始时间升序，便于调用方直接落库
        out.sort(Comparator.comparing(Group::from));
        return out;
    }

    /** 同一张表的异常按"相邻间隔 < 窗口"链式合并。 */
    private static List<Group> chain(List<Anomaly> sorted, Duration window) {
        List<Group> out = new ArrayList<>();
        List<Anomaly> current = new ArrayList<>();
        long tableId = sorted.get(0).tableId();

        for (Anomaly a : sorted) {
            if (current.isEmpty()) {
                current.add(a);
                continue;
            }
            Anomaly last = current.get(current.size() - 1);
            // **相邻**间隔，不是首尾差：见类注释
            boolean withinWindow = !a.at().isAfter(last.at().plus(window));
            if (withinWindow) {
                current.add(a);
            } else {
                out.add(finish(tableId, current));
                current = new ArrayList<>();
                current.add(a);
            }
        }
        if (!current.isEmpty()) {
            out.add(finish(tableId, current));
        }
        return out;
    }

    private static Group finish(long tableId, List<Anomaly> anomalies) {
        LocalDateTime from = anomalies.get(0).at();
        LocalDateTime to = anomalies.get(anomalies.size() - 1).at();
        return new Group(tableId, anomalies, from, to,
                severityOf(anomalies));
    }

    /**
     * 组内严重度：最高者 + 数量加权。
     *
     * <p>注意用的是**组内最高**而不是"第一个"——异常是按时间排好的，
     * 第一个不一定最严重。
     */
    static IncidentSeverity severityOf(List<Anomaly> anomalies) {
        if (anomalies.isEmpty()) {
            return IncidentSeverity.LOW;
        }
        AnomalySeverity worst = AnomalySeverity.LOW;
        for (Anomaly a : anomalies) {
            if (a.severity() != null && a.severity().compareTo(worst) > 0) {
                worst = a.severity();
            }
        }
        return IncidentSeverity.of(worst, anomalies.size());
    }
}
