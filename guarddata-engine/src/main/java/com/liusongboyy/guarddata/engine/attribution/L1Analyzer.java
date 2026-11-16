package com.liusongboyy.guarddata.engine.attribution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L1 数据层排查（需求 F5.1 / 验收 A2）。**纯函数。**
 *
 * <h2>它先于所有维度下钻，因为"数据没进来"是最常见的根因</h2>
 *
 * <p>如果行数掉了 38%、金额也掉了 38%，那问题不在金额的口径或某个区域，
 * 而在上游根本没送数据。此时再去做 L2 维度下钻是在浪费预算，
 * 而且会给出一个误导性的结论（"华东解释了 80%"——但华东的占比根本没变，
 * 只是整体等比例缩小）。
 *
 * <h2>判据是量化比较，不是启发式</h2>
 *
 * <ul>
 *   <li>行数偏离与当前指标偏离**同号且量级接近**（差值 ≤ 5 个百分点）→ 数据没进来</li>
 *   <li>行数正常 → 排除"没进来"，进入 L2</li>
 *   <li>空值率突增且当前指标是列级空值率 → 指向该列</li>
 * </ul>
 *
 * <p>用"量级接近"而不是"方向相同"：行数掉 1%、金额掉 40% 时，
 * 前者只是正常波动，不构成"数据没进来"的证据。
 */
public final class L1Analyzer {

    /** 两个偏离被认为"同幅"的容差（5 个百分点）。 */
    static final double SAME_MAGNITUDE_TOLERANCE = 0.05;

    private L1Analyzer() {
    }

    /**
     * 产出 L1 findings。
     *
     * @param plan 归因输入
     * @return L1 的 finding 列表；可能是空（没有可对照的信号）
     */
    public static List<Finding> analyze(AttributionPlan plan) {
        if (plan == null || plan.l1Signals().isEmpty()) {
            return List.of();
        }
        List<Finding> out = new ArrayList<>();
        double current = plan.anomaly().deviation();

        // ── 找同行数的对照信号 ──
        //
        // **当前异常自身不能充当"行数对照"。** 若当前指标就是 ROW_COUNT，
        // 那么"行数偏离"与"当前指标偏离"是同一条信号，同幅判定恒成立，
        // 结论永远是"数据没进来"——而那会让维度下钻被跳过。
        //
        // 判据：找到的 ROW_COUNT 信号不能是当前指标自身。
        // 当前指标按 metricType 与 column 识别（self 信号由 service 放在最后）。
        String currentType = upper(plan.anomaly().metricType());
        String currentColumn = plan.anomaly().columnName();

        AttributionPlan.L1Signal rowCount = plan.l1Signals().stream()
                .filter(s -> "ROW_COUNT".equals(upper(s.metricType())))
                .filter(s -> !isSelfSignal(s, currentType, currentColumn))
                .findFirst()
                .orElse(currentType.equals("ROW_COUNT") ? null
                        : plan.l1Signals().stream()
                                .filter(s -> "ROW_COUNT".equals(upper(s.metricType())))
                                .findFirst().orElse(null));

        if (rowCount != null) {
            double rowDev = rowCount.deviation();
            boolean sameDirection = Math.signum(rowDev) == Math.signum(current)
                    && Math.signum(current) != 0;
            boolean sameMagnitude = Math.abs(Math.abs(rowDev) - Math.abs(current))
                    <= SAME_MAGNITUDE_TOLERANCE;

            if (sameDirection && sameMagnitude) {
                // 最确定的结论：数据没进来
                out.add(Finding.builder(Finding.Layer.L1,
                                "表行数与当前指标同幅变化，判断为「数据没有进来」"
                                        + "——问题不在指标口径或某个切片，应查上游加载")
                        .evidence("当前指标偏离", pct(current))
                        .evidence("表行数偏离", pct(rowDev))
                        .evidence("两者相差", pct(Math.abs(Math.abs(rowDev) - Math.abs(current))))
                        .source("gd_check_run 同期指标点")
                        .build());
                return out;
            }
            if (rowCount.alsoFailed() && !sameMagnitude) {
                out.add(Finding.builder(Finding.Layer.L1,
                                "表行数也异常，但幅度与当前指标不同，"
                                        + "说明行的变化不是唯一原因，继续按维度下钻")
                        .evidence("当前指标偏离", pct(current))
                        .evidence("表行数偏离", pct(rowDev))
                        .source("gd_check_run 同期指标点")
                        .build());
            } else if (!rowCount.alsoFailed()) {
                out.add(Finding.builder(Finding.Layer.L1,
                                "表行数正常，排除了「数据没进来」——"
                                        + "问题在该指标本身或某个切片")
                        .evidence("当前指标偏离", pct(current))
                        .evidence("表行数偏离", pct(rowDev))
                        .source("gd_check_run 同期指标点")
                        .build());
            }
        }

        // ── 延迟信号 ──
        AttributionPlan.L1Signal freshness = plan.l1Signals().stream()
                .filter(s -> "FRESHNESS".equals(upper(s.metricType())))
                .findFirst().orElse(null);
        if (freshness != null && freshness.alsoFailed()) {
            out.add(Finding.builder(Finding.Layer.L1,
                            "数据延迟也异常，分区可能尚未产出完毕——"
                                    + "当前结论可能只是「数据还没到齐」的中间态")
                    .evidence("延迟偏离", pct(freshness.deviation()))
                    .source("gd_check_run 同期指标点")
                    .build());
        }

        // ── 空值率信号（列级）──
        List<AttributionPlan.L1Signal> nullRates = plan.l1Signals().stream()
                .filter(s -> "NULL_RATE".equals(upper(s.metricType())))
                .filter(AttributionPlan.L1Signal::isColumnLevel)
                .filter(s -> s.alsoFailed() && s.deviation() > 0)
                .toList();
        if (!nullRates.isEmpty()) {
            // 在自己的列上也空值率突增 → 直接指向该列
            boolean self = nullRates.stream()
                    .anyMatch(s -> s.columnName() != null
                            && s.columnName().equals(currentColumn));
            if (self) {
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("列名", currentColumn);
                ev.put("空值率偏离", pct(current));
                out.add(Finding.builder(Finding.Layer.L1,
                                "该列自身的空值率突增，异常起点就是这一列")
                        .evidenceAll(ev)
                        .source("gd_check_run 同期指标点")
                        .build());
            } else {
                out.add(Finding.builder(Finding.Layer.L1,
                                "同期另有 %d 个列的空值率也突增，可能是上游写入逻辑变更"
                                        .formatted(nullRates.size()))
                        .evidence("涉及列数", nullRates.size())
                        .evidence("当前列", currentColumn == null ? "-" : currentColumn)
                        .source("gd_check_run 同期指标点")
                        .build());
            }
        } else if (nullRates.isEmpty() && "NULL_RATE".equals(upper(plan.anomaly().metricType()))
                && current > 0) {
            // 当前就是空值率异常，但没有其它列也异常 → 是单列问题
            out.add(Finding.builder(Finding.Layer.L1,
                            "只有该列的空值率异常，其它列正常——"
                                    + "应是该列的写入或上游字段变更")
                    .evidence("列名", plan.anomaly().columnName())
                    .evidence("空值率偏离", pct(current))
                    .source("gd_check_run 同期指标点")
                    .build());
        }

        return out;
    }

    /**
     * 这条信号是不是当前异常自身。
     *
     * <p>同 metricType 且同 columnName 即视为自身。行数检查 column 为 null，
     * 而列级检查有列名——所以"行数 vs 空值率"不会被误判为同一信号。
     */
    private static boolean isSelfSignal(AttributionPlan.L1Signal s, String currentType,
                                        String currentColumn) {
        if (!currentType.equals(upper(s.metricType()))) {
            return false;
        }
        String sc = s.columnName();
        boolean bothNull = (sc == null || sc.isBlank())
                && (currentColumn == null || currentColumn.isBlank());
        return bothNull || (sc != null && sc.equals(currentColumn));
    }

    private static String upper(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT);
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%+.1f%%", v * 100);
    }
}
