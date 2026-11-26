package com.liusongboyy.guarddata.engine.hypothesis;

import com.liusongboyy.guarddata.engine.attribution.Finding;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结论里的数字白名单。**纯函数。**
 *
 * <p>思路照搬 chatdata 的 {@code NarrativeGuard}（那边踩过的坑不必重踩），
 * 但补了一处它没有的：**中文单位**（万 / 亿）。
 *
 * <h2>为什么必须有这一层</h2>
 *
 * <p>模型写结论时最容易出的错不是语法，而是**编一个看起来合理的数字**。
 * 这类错误在界面上完全可信：句子通顺、量级合理，用户没有别的途径核对。
 *
 * <p>所以：结论里出现的每一个数字，都必须能在 findings 的 evidence 里找到。
 * 找不到就整条丢弃——宁可少给一条假设，也不给一个无法溯源的数字。
 *
 * <h2>三种等价关系</h2>
 *
 * <ol>
 *   <li><b>舍入</b>：62.34% 写成 62.3% 或 62%</li>
 *   <li><b>百分比形态</b>：evidence 里 0.62，结论写 62%</li>
 *   <li><b>中文单位</b>：evidence 里 1234567，结论写 123.4 万</li>
 * </ol>
 *
 * <p>chatdata 靠相对误差容忍解决了前两个（1,234,567 → 123.4 万的相对误差
 * 只有 0.005%，恰好落在 1% 内），但它**没有识别"万"这个单位本身**——
 * 于是「123.4 万」会被解析成 123.4，与 1234567 相差 10000 倍。
 * 那是靠误差容忍救不回来的，必须显式换算。
 */
public final class NumberWhitelist {

    /** 数字 + 可选中文单位。千分位逗号一并吃掉。 */
    private static final Pattern NUMBER_WITH_UNIT = Pattern.compile(
            "(-?\\d[\\d,]*(?:\\.\\d+)?)\\s*(亿|万)?");

    /**
     * 日期与时间窗形态：{@code 11-13}、{@code 2026-11-13}、{@code 11/13}、
     * {@code 11:30}。**这些数字不参与白名单校验。**
     *
     * <p>不排除的话，「查 11-13 华东的定价配置」会被解析成数字 11 与 -13，
     * 而它们不在 evidence 里——于是一条**完全正确的建议**被误杀。
     *
     * <p>而误杀的代价比漏放高得多：模型多写一个日期是正常表达，
     * 而系统因此丢掉整条假设，用户看到的是"什么都没说"。
     */
    private static final Pattern DATE_LIKE = Pattern.compile(
            "\\d{1,4}[-/.]\\d{1,2}(?:[-/.]\\d{1,2})?(?:\\s*\\d{1,2}:\\d{2})?");

    /** 绝对误差：覆盖 62.34 → 62.3 的舍入。 */
    private static final BigDecimal ABS_TOLERANCE = new BigDecimal("0.05");

    /** 相对误差：覆盖大数上的舍入。 */
    private static final BigDecimal REL_TOLERANCE = new BigDecimal("0.01");

    private static final BigDecimal YI = new BigDecimal("100000000");
    private static final BigDecimal WAN = new BigDecimal("10000");

    private NumberWhitelist() {
    }

    /**
     * 校验。
     *
     * @param text     模型的输出
     * @param findings 归因产出的事实
     * @return 违规说明；空表示通过
     */
    public static Optional<String> violation(String text, List<Finding> findings) {
        return violation(text, findings, Set.of());
    }

    /**
     * 带"结构性数字"的校验。
     *
     * <h2>为什么需要它</h2>
     *
     * <p>有些数字**不是业务数据，但确实是本次计算的一部分**。典型是
     * **归因阈值**（默认 67%）：模型会说「另外三个维度降幅分散，没有单一切片
     * 超过 67%」——那是完全正确的解释，而 67 不在任何 finding 的 evidence 里
     * （它是算法参数，不是算出来的数）。
     *
     * <p>不放行的话，这条**有价值的补充说明会被整条丢弃**，而它回答的正是
     * 「为什么那几个维度没归因到」。
     *
     * <p>放行它是安全的：阈值是一个**常量**，模型编不出别的值——
     * 它写 66% 或 68% 仍然会被拦。
     *
     * @param structural 额外的允许值（算法参数、结果集规模等）
     */
    public static Optional<String> violation(String text, List<Finding> findings,
                                             Set<BigDecimal> structural) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Set<BigDecimal> allowed = allowedNumbers(findings);
        if (structural != null) {
            for (BigDecimal b : structural) {
                // 与 evidence 里的数值同样处理：本体 + 百分比形态
                allowed.add(b);
                allowed.add(b.multiply(BigDecimal.valueOf(100)));
            }
        }
        List<String> unknown = new ArrayList<>();

        // **先挖掉日期段再找数字。** 见 DATE_LIKE 的说明：
        // 「11-13」里的 11 与 -13 不是业务数字，当成业务数字会误杀正确建议
        String scrubbed = DATE_LIKE.matcher(text).replaceAll(" ");

        Matcher m = NUMBER_WITH_UNIT.matcher(scrubbed);
        while (m.find()) {
            String raw = m.group(1).replace(",", "");
            String unit = m.group(2);
            BigDecimal n;
            try {
                n = new BigDecimal(raw);
            } catch (NumberFormatException e) {
                continue;
            }
            if (unit != null) {
                n = n.multiply("亿".equals(unit) ? YI : WAN);
            }
            if (isStructural(n)) {
                continue;
            }
            if (!matchesAllowed(allowed, n)) {
                unknown.add(m.group().trim());
            }
        }
        if (unknown.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of("引用了证据里没有的数字：" + String.join("、", unknown));
    }

    /**
     * 结构性数字：1–4 的整数。
     *
     * <p>它们是「3 项指标异常」「2 个维度」这类叙述，不进 evidence 也无害。
     * <b>不豁免 5 以上</b>——那多半是业务数字（「5 个新取值」要能溯源）。
     *
     * <p>这条与 chatdata 一致。它的代价是：模型不能自由说"5 个切片"，
     * 除非 5 真的在 evidence 里。这是刻意的——那个 5 是它该算的，不是该猜的。
     */
    private static boolean isStructural(BigDecimal n) {
        return n.stripTrailingZeros().scale() <= 0
                && n.abs().compareTo(BigDecimal.ONE) >= 0
                && n.abs().compareTo(new BigDecimal("4")) <= 0;
    }

    private static boolean matchesAllowed(Set<BigDecimal> allowed, BigDecimal n) {
        for (BigDecimal a : allowed) {
            // **按绝对值比**：evidence 存的是 -0.25（下降），而结论写成
            // 「下降了 25%」（正数）。符号由文字承担，数值本身没变
            if (closeEnough(a, n) || closeEnough(a.abs(), n.abs())) {
                return true;
            }
        }
        return false;
    }

    private static boolean closeEnough(BigDecimal a, BigDecimal b) {
        BigDecimal diff = a.subtract(b).abs();
        if (diff.compareTo(ABS_TOLERANCE) <= 0) {
            return true;
        }
        return a.signum() != 0
                && diff.divide(a.abs(), 6, RoundingMode.HALF_UP)
                .compareTo(REL_TOLERANCE) <= 0;
    }

    /** evidence 里所有数值，加上它们的百分比形态（0.62 → 62）。 */
    private static Set<BigDecimal> allowedNumbers(List<Finding> findings) {
        Set<BigDecimal> out = new LinkedHashSet<>();
        if (findings == null) {
            return out;
        }
        for (Finding f : findings) {
            for (Object v : f.evidence().values()) {
                collect(v, out);
            }
        }
        return out;
    }

    private static void collect(Object v, Set<BigDecimal> out) {
        if (v == null) {
            return;
        }
        if (v instanceof BigDecimal b) {
            out.add(b);
            out.add(b.multiply(BigDecimal.valueOf(100)));
            return;
        }
        if (v instanceof Number n) {
            BigDecimal b;
            try {
                b = new BigDecimal(n.toString());
            } catch (NumberFormatException e) {
                return;
            }
            out.add(b);
            out.add(b.multiply(BigDecimal.valueOf(100)));
            return;
        }
        // 字符串形态：evidence 里有些值是 "82%" 或 "0.82" 这样的字符串
        // （见 AttributionEngine 的 evidence 构造）。不解析它们的话，
        // 模型引用这些数会被误杀
        String s = String.valueOf(v).trim();
        Matcher m = NUMBER_WITH_UNIT.matcher(s);
        while (m.find()) {
            try {
                BigDecimal b = new BigDecimal(m.group(1).replace(",", ""));
                String unit = m.group(2);
                if (unit != null) {
                    b = b.multiply("亿".equals(unit) ? YI : WAN);
                }
                out.add(b);
                out.add(b.multiply(BigDecimal.valueOf(100)));
            } catch (NumberFormatException ignored) {
                // 不是数字的字符串跳过
            }
        }
    }

    /**
     * 把 findings 机械拼成一段话。
     *
     * <p>模型不可用或全部假设被拒时的兜底。读起来生硬，但每个数字都可溯源——
     * 这比"读起来像人写的，但数字是编的"好得多。
     */
    public static String deterministicSummary(List<Finding> findings) {
        if (findings == null || findings.isEmpty()) {
            return null;
        }
        return String.join("；", findings.stream().map(Finding::statement).toList()) + "。";
    }
}
