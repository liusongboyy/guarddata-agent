package com.liusongboyy.guarddata.engine.calibrate;

import com.liusongboyy.guarddata.engine.detect.BaselineSpec;
import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.detect.MetricPoint;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 阈值校准命令行。**engine 不带 Spring，就是为了它能直接 java -cp 跑。**
 *
 * <h2>用法</h2>
 *
 * <pre>
 * java -cp guarddata-engine.jar:mysql-connector-j.jar \
 *   com.liusongboyy.guarddata.engine.calibrate.Calibrate \
 *   --jdbc "jdbc:mysql://127.0.0.1:3306/guarddata_ask" \
 *   --user root --password xxx \
 *   --check 42 --from 2026-01-01 --to 2026-11-01 \
 *   --threshold 2.0,2.5,3.0,3.5,4.0
 * </pre>
 *
 * <h2>它读什么、不读什么</h2>
 *
 * <p>只读 {@code gd_metric_point} 与 {@code gd_check}（取判定配置），
 * <b>不碰业务库</b>。所以它能在任何环境下安全地跑——
 * 这是"改了基线算法之后立刻能知道误报变多还是变少"的前提。
 *
 * <h2>输出</h2>
 *
 * <p>每个阈值一行触发统计，外加触发明细（日期 / 值 / z）供人工标注真/假。
 * 标注结果决定了最终选哪个阈值——工具只给数据，不替人做决定。
 */
public final class Calibrate {

    public static void main(String[] args) {
        try {
            Options o = Options.parse(args);
            run(o);
        } catch (IllegalArgumentException e) {
            System.err.println("参数错误：" + e.getMessage());
            System.err.println();
            usage();
            System.exit(2);
        } catch (Exception e) {
            System.err.println("执行失败：" + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    /** 参数。 */
    record Options(String jdbcUrl, String user, String password, long checkId,
                   LocalDate from, LocalDate to, List<Double> thresholds,
                   boolean detail) {

        static Options parse(String[] args) {
            String jdbc = null;
            String user = null;
            String password = null;
            Long checkId = null;
            LocalDate from = null;
            LocalDate to = LocalDate.now();
            List<Double> thresholds = CalibrationSweep.DEFAULT_THRESHOLDS;
            boolean detail = true;

            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "--jdbc" -> jdbc = next(args, ++i, a);
                    case "--user" -> user = next(args, ++i, a);
                    case "--password" -> password = next(args, ++i, a);
                    case "--check" -> checkId = Long.parseLong(next(args, ++i, a));
                    case "--from" -> from = LocalDate.parse(next(args, ++i, a));
                    case "--to" -> to = LocalDate.parse(next(args, ++i, a));
                    case "--threshold" -> thresholds = parseThresholds(next(args, ++i, a));
                    case "--no-detail" -> detail = false;
                    case "-h", "--help" -> {
                        usage();
                        System.exit(0);
                    }
                    default -> throw new IllegalArgumentException("未知参数：" + a);
                }
            }

            require(jdbc, "--jdbc");
            require(user, "--user");
            require(checkId, "--check");
            require(from, "--from");
            if (from.isAfter(to)) {
                throw new IllegalArgumentException("--from 不能晚于 --to");
            }
            return new Options(jdbc, user, password == null ? "" : password,
                    checkId, from, to, thresholds, detail);
        }

        private static void require(Object v, String name) {
            if (v == null) {
                throw new IllegalArgumentException("缺少必填参数 " + name);
            }
        }

        private static String next(String[] args, int i, String flag) {
            if (i >= args.length) {
                throw new IllegalArgumentException(flag + " 后面缺少值");
            }
            return args[i];
        }

        private static List<Double> parseThresholds(String raw) {
            List<Double> out = new ArrayList<>();
            for (String s : raw.split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) {
                    double d = Double.parseDouble(t);
                    if (d <= 0) {
                        throw new IllegalArgumentException("阈值必须为正：" + d);
                    }
                    out.add(d);
                }
            }
            if (out.isEmpty()) {
                throw new IllegalArgumentException("至少要给一个阈值");
            }
            return List.copyOf(out);
        }
    }

    static void run(Options o) throws Exception {
        try (Connection c = DriverManager.getConnection(o.jdbcUrl(), o.user(), o.password())) {

            String checkName = loadCheckName(c, o.checkId());
            if (checkName == null) {
                System.err.println("检查不存在：id=" + o.checkId());
                System.exit(3);
            }

            List<MetricPoint> points = loadPoints(c, o.checkId(), o.from(), o.to());
            if (points.isEmpty()) {
                System.out.printf("检查 %d「%s」在 %s ~ %s 之间没有指标点。%n",
                        o.checkId(), checkName, o.from(), o.to());
                System.out.println("提示：灰度期要先让检查跑够时间（默认 OBSERVING 只记录）。");
                return;
            }

            System.out.printf("检查 %d「%s」%n", o.checkId(), checkName);
            System.out.printf("指标点 %d 个，范围 %s ~ %s%n%n",
                    points.size(), o.from(), o.to());

            var results = CalibrationSweep.sweep(points,
                    BaselineSpec.defaults(), DetectionSpec.defaults(), o.thresholds());

            System.out.println("── 阈值扫描 ──");
            for (var r : results) {
                System.out.println("  " + r.describe());
            }
            System.out.println();
            System.out.println("  说明：判定有两档——z ≥ 阈值 → FAIL（进告警卡片），");
            System.out.println("        z ≥ 阈值的一半 → WARN（只为留意）。调阈值要看 **FAIL 率**。");
            System.out.println();

            if (o.detail()) {
                System.out.println("── 触发明细（逐条标注真 / 假）──");
                System.out.println("  FAIL 才是要统计的；WARN 只是「留意一下」，别当误报。");
                System.out.println();
                for (var r : results) {
                    if (r.dates().isEmpty()) {
                        continue;
                    }
                    System.out.printf("z≥%.1f：%n", r.threshold());
                    for (var t : r.dates()) {
                        System.out.printf("  %s  %-4s  值=%-12s 基线中心=%-12s z=%-8s  [真/假?]%n",
                                t.ts(), t.status(), fmt(t.value()), fmt(t.center()), fmt(t.z()));
                    }
                    System.out.println();
                }
            }

            System.out.println("── 下一步 ──");
            System.out.println("  1. 逐条看上面的触发，人工标「真异常」还是「误报」");
            System.out.println("  2. 选让误报率 < 15% 的那个阈值");
            System.out.println("  3. 写进检查的 detect_json（zThresholdFull）");
            System.out.println();
            System.out.println("  **工具只给数据，不替你决定。** 阈值取决于业务能容忍的误报量。");
        }
    }

    private static String loadCheckName(Connection c, long checkId) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT name FROM gd_check WHERE id = ?")) {
            ps.setLong(1, checkId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static List<MetricPoint> loadPoints(Connection c, long checkId,
                                                LocalDate from, LocalDate to) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT value, ts, sampled, sample_ratio
                FROM gd_metric_point
                WHERE check_id = ?
                  AND ts >= ?
                  AND ts < ?
                ORDER BY ts
                """)) {
            ps.setLong(1, checkId);
            ps.setObject(2, LocalDateTime.of(from, java.time.LocalTime.MIN));
            ps.setObject(3, LocalDateTime.of(to.plusDays(1), java.time.LocalTime.MIN));

            List<MetricPoint> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal v = rs.getBigDecimal("value");
                    LocalDateTime ts = rs.getObject("ts", LocalDateTime.class);
                    boolean sampled = rs.getBoolean("sampled");
                    BigDecimal ratio = rs.getBigDecimal("sample_ratio");
                    out.add(new MetricPoint(v.doubleValue(), ts, sampled,
                            ratio == null ? null : ratio.doubleValue()));
                }
            }
            return out;
        }
    }

    private static String fmt(double v) {
        if (!Double.isFinite(v)) {
            return "-";
        }
        return String.format(Locale.ROOT, "%.4g", v);
    }

    private static void usage() {
        System.out.println("""
                阈值校准：用历史指标点对不同 z 阈值重跑判定，看触发次数。

                用法：
                  java -cp guarddata-engine.jar:mysql-connector-j.jar \\
                    com.liusongboyy.guarddata.engine.calibrate.Calibrate \\
                    --jdbc <url> --user <user> --password <pwd> \\
                    --check <id> --from <yyyy-MM-dd> --to <yyyy-MM-dd> \\
                    [--threshold 2.0,2.5,3.0,3.5,4.0] [--no-detail]

                只读 gd_metric_point 与 gd_check，不碰业务库。
                """);
    }

    private Calibrate() {
    }
}
