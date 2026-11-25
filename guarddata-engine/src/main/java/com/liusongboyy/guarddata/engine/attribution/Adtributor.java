package com.liusongboyy.guarddata.engine.attribution;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adtributor 单维度归因（Bhagwan et al., NSDI'14）。**纯函数。**
 *
 * <h2>两个指标，回答两个不同的问题</h2>
 *
 * <table>
 *   <tr><th>指标</th><th>算法</th><th>回答</th></tr>
 *   <tr><td>EP</td><td>{@code delta_i / totalDelta}</td><td>它解释了多少</td></tr>
 *   <tr><td>surprise</td><td>该取值占比的 JS 散度</td><td>这个维度是不是问题所在地</td></tr>
 * </table>
 *
 * <p><strong>两个都要。</strong>EP 高但 surprise 低，说明只是自然波动被放大——
 * 一个本来就占 80% 的大区正常波动时 EP 必然高，但那不是"它出了问题"。
 *
 * <h2>为什么 JS 散度而不是 KL</h2>
 *
 * <p>KL 散度不对称且在一侧为 0 时无定义——而归因里"基期没有这个取值"
 * （新增渠道）是常见情形。JS 是对称且有界的（以 2 为底时 ≤ 1），
 * 两个性质都恰好是我们需要的。
 *
 * <h2>阈值 67% 的依据</h2>
 *
 * <p>Adtributor 原文的经验值。它回答的是"要几个取值才能解释大部分变化"——
 * 太高会让多数情形"无法归因"，太低会把无关的取值也算进来。
 * 这是 issue 04 明确的 67%，M5 校准期可以调。
 */
public final class Adtributor {

    /** 默认解释力阈值（Adtributor 原文 / issue 04）。 */
    public static final double DEFAULT_THRESHOLD = 0.67;

    private Adtributor() {
    }

    /**
     * 对两期分布排序。
     *
     * @param base    基期分布（取值 → 值）
     * @param current 本期分布
     * @param threshold 解释力阈值，∈ (0,1)
     * @return 按 EP 降序（最负的变化在前）的对比结果
     * @throws IllegalArgumentException 阈值为 0 或 1
     */
    public static List<AttributedValue> rank(Map<String, Double> base,
                                             Map<String, Double> current,
                                             double threshold) {
        validateThreshold(threshold);
        if (base == null || current == null) {
            return List.of();
        }
        Map<String, Double> b = normalize(base);
        Map<String, Double> c = normalize(current);
        if (b.isEmpty() && c.isEmpty()) {
            return List.of();
        }

        double baseTotal = sum(b);
        double currentTotal = sum(c);
        double totalDelta = currentTotal - baseTotal;

        Set<String> keys = new LinkedHashSet<>(b.keySet());
        keys.addAll(c.keySet());

        // 各取值的占比，供 JS 散度用
        Map<String, Double> baseShare = shares(b, baseTotal);
        Map<String, Double> currentShare = shares(c, currentTotal);

        List<AttributedValue> out = new ArrayList<>(keys.size());
        for (String key : keys) {
            double bv = b.getOrDefault(key, 0.0);
            double cv = c.getOrDefault(key, 0.0);
            double delta = cv - bv;
            // 总变化为零时 EP 无定义：给 0（不是 NaN），
            // 因为下游会拿它排序，而 NaN 会让 sort 的结果不稳定
            double ep = totalDelta == 0 ? 0.0 : delta / totalDelta;
            out.add(new AttributedValue(
                    key, bv, cv, delta,
                    baseShare.getOrDefault(key, 0.0),
                    currentShare.getOrDefault(key, 0.0),
                    ep,
                    pointwiseSurpriseOf(key, baseShare, currentShare)));
        }

        // EP 降序：最负的 delta / 负的 totalDelta = 正的最大值。
        // 也就是说"降幅的主要贡献者"排在最前。增长场景同理
        out.sort(Comparator.comparingDouble(AttributedValue::explanationPower).reversed()
                .thenComparing(AttributedValue::value));
        return out;
    }

    /**
     * 选出能解释阈值的最小取值集。
     *
     * @param base      基期分布
     * @param current   本期分布
     * @param threshold 解释力阈值（默认 {@link #DEFAULT_THRESHOLD}）
     * @return 选择结果；算不了时 {@code skipReason} 非空
     */
    public static Selection select(Map<String, Double> base, Map<String, Double> current,
                                   double threshold) {
        validateThreshold(threshold);
        if (base == null && current == null) {
            return Selection.skipped("两期都没有数据");
        }
        Map<String, Double> b = base == null ? Map.of() : normalize(base);
        Map<String, Double> c = current == null ? Map.of() : normalize(current);
        if (b.isEmpty() && c.isEmpty()) {
            return Selection.skipped("两期都没有数据");
        }

        double baseTotal = sum(b);
        double currentTotal = sum(c);

        // 基期为空：全部是新增。此时 JS 散度无定义（没有基期分布可比），
        // 但 EP 是完全确定的——全是 100%。这不算"算不了"
        if (baseTotal == 0 && currentTotal > 0) {
            List<AttributedValue> all = rank(b, c, threshold).stream()
                    .filter(v -> v.delta() > 0)
                    .toList();
            if (all.isEmpty()) {
                return Selection.skipped("基期与本期都没有数据");
            }
            return new Selection(all.subList(0, Math.min(1, all.size())), true,
                    currentTotal, null);
        }

        // 一方为零时 JS 散度无定义（占比是 0/0）
        if (baseTotal == 0) {
            return Selection.skipped("基期与本期都没有数据");
        }
        if (currentTotal == 0) {
            // 本期全空：整张表没数据了。
            //
            // EP 在数学上是确定的（每个 delta = -baseValue，全为 1/n），
            // 但"哪个切片造成的"这个问题**没有意义**——全都归零了。
            // 强行选出会输出"A 解释了 100%"，而真相是整个表空了，
            // 该查的是上游加载而不是某个区域。
            return Selection.skipped(
                    "本期总值为零（%s → 0），整张表在该时间窗内没有数据。"
                            .formatted(fmt(baseTotal))
                            + "这不是某个切片的问题，应查上游加载是否中断");
        }

        double totalDelta = currentTotal - baseTotal;
        if (Math.abs(totalDelta) < 1e-12) {
            return Selection.skipped(
                    "总变化为零（%s → %s），各取值的变化互相抵消，无法用 EP 分解"
                            .formatted(fmt(baseTotal), fmt(currentTotal)));
        }

        List<AttributedValue> ranked = rank(b, c, threshold);

        // 贪心：按 EP 绝对值降序取，直到累计覆盖达到阈值。
        // 用绝对值是因为增长与下跌都可能发生，而"解释力"是相对的
        List<AttributedValue> byAbsEp = new ArrayList<>(ranked);
        byAbsEp.sort(Comparator
                .comparingDouble((AttributedValue v) -> Math.abs(v.explanationPower()))
                .reversed()
                .thenComparing(AttributedValue::value));

        List<AttributedValue> picked = new ArrayList<>();
        double acc = 0;
        for (AttributedValue v : byAbsEp) {
            if (acc >= threshold) {
                break;
            }
            // 解释力为 0 的取值（没变化）不该被选进来充数
            if (Math.abs(v.explanationPower()) < 1e-12) {
                continue;
            }
            picked.add(v);
            acc += Math.abs(v.explanationPower());
        }

        // **完全分散时不算"找到原因"。**
        //
        // 五个取值各降 20% 时，贪心累加 4 个就到 80% ≥ 67%，
        // 于是输出"这 4 个解释了 80%"——但那等于没归因：
        // 每个切片降得一样多，说明问题不在任何切片上，
        // 更可能是口径变化或整体业务变化（验收 A5）。
        //
        // 判据：选中的取值里，**最大单个 EP 必须显著高于剩余取值的平均**。
        // 门槛取阈值的 1.5 倍（67% → 100%？不对）——用更直接的判据：
        // 首位 EP 必须 ≥ 阈值的 1/2，否则它只是"分散中的第一名"。
        // **必须严格大于，不能取等。**
        //
        // 四个取值各降 50% 时每个 EP 都是 0.25，而 threshold=0.5 时
        // threshold/2 也正好是 0.25 —— 用 >= 会把这个完全均分的场景
        // 判成"集中"，于是输出"某两个切片解释了 50%"，而真相是
        // 四个切片一模一样。实测踩到：交叉下钻在等分数据上误报。
        //
        // 取严格大于之后，均分场景的 EP 恰好等于边界，被正确判为分散。
        boolean concentrated = !picked.isEmpty()
                && Math.abs(picked.get(0).explanationPower()) > threshold / 2.0;

        List<AttributedValue> ordered = new ArrayList<>(picked);
        ordered.sort(Comparator.comparingDouble(AttributedValue::explanationPower).reversed());

        if (!concentrated) {
            // **分散不是"算不了"，是"算了但没有突出者"**。
            // skipReason 保持 null，让调用方能把它当成有效结论
            // （"降幅分散"是验收 A5 要求的输出，不是跳过）
            return new Selection(List.of(), false, totalDelta, null);
        }
        return new Selection(ordered, acc >= threshold, totalDelta, null);
    }

    /**
     * JS 散度（以 2 为底，∈ [0,1]）。
     *
     * <p>{@code JSD(P||Q) = H((P+Q)/2) - (H(P) + H(Q))/2}
     *
     * <p>两期总和不相等时先归一化成分布——我们比的是"结构"，
     * 不是绝对量。绝对量的变化已经由 EP 回答了。
     */
    public static double jsDivergence(Map<String, Double> p, Map<String, Double> q) {
        Map<String, Double> a = normalize(p == null ? Map.of() : p);
        Map<String, Double> b = normalize(q == null ? Map.of() : q);
        double sumA = sum(a);
        double sumB = sum(b);
        if (sumA == 0 || sumB == 0) {
            // 一方为空时 JS 无定义。返回 0 而不是 NaN：
            // 调用方（rank）在那种情形下会用别的判据，而 NaN 会污染排序
            return 0.0;
        }
        Set<String> keys = new LinkedHashSet<>(a.keySet());
        keys.addAll(b.keySet());

        // JSD(P||Q) = H(M) - (H(P) + H(Q)) / 2，M = (P+Q)/2
        //
        // **三个熵必须各自完整求和，不能逐项混合。**
        // 写成 Σ[mi·log mi - ½pi·log pi - ½qi·log qi] 时符号会抵消错，
        // 得到负数——而负的"散度"在排序里看起来完全正常，
        // 只是把最该关注的取值排到了最后。
        double hM = 0;
        double hP = 0;
        double hQ = 0;
        for (String k : keys) {
            double pi = a.getOrDefault(k, 0.0) / sumA;
            double qi = b.getOrDefault(k, 0.0) / sumB;
            double mi = (pi + qi) / 2.0;
            hM -= mi * log2(mi);
            hP -= pi * log2(pi);
            hQ -= qi * log2(qi);
        }
        double jsd = hM - (hP + hQ) / 2.0;
        // 浮点误差可能让它略微超出 [0,1]
        return Math.max(0.0, Math.min(1.0, jsd));
    }

    /**
     * 单个取值对整体 JS 散度的**贡献**（pointwise JSD）。
     *
     * <pre>
     * contrib_i = ½ · (p_i·log₂(p_i/m_i) + q_i·log₂(q_i/m_i))，m_i = (p_i+q_i)/2
     * </pre>
     *
     * <p>这个量非负，且各取值之和恰好等于整体 JSD——所以"按 surprise 排序"
     * 与"按对整体散度的贡献排序"是同一件事。
     *
     * <h2>为什么不用"该取值 vs 其余"的二分法</h2>
     *
     * <p>二分法在只有两个取值时会退化：华东 0.95→0.60 与华南 0.05→0.40
     * 在"self/rest"表示下是同一个分布的翻转，JSD 必然相等——
     * 于是最大的变动者与小变动者得到一样的 surprise，排序失效。
     * 这个 bug 的表现是"归因总能选出人，但选的不对"，很难被发现。
     */
    private static double pointwiseSurpriseOf(String key, Map<String, Double> baseShare,
                                              Map<String, Double> currentShare) {
        double p = baseShare.getOrDefault(key, 0.0);
        double q = currentShare.getOrDefault(key, 0.0);
        if (p == 0 && q == 0) {
            return 0.0;
        }
        double m = (p + q) / 2.0;
        if (m <= 0) {
            return 0.0;
        }
        double c = 0.5 * (p * log2(p / m) + q * log2(q / m));
        return Math.max(0.0, c);
    }

    private static Map<String, Double> shares(Map<String, Double> values, double total) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (total == 0) {
            return out;
        }
        values.forEach((k, v) -> out.put(k, v / total));
        return out;
    }

    private static Map<String, Double> normalize(Map<String, Double> m) {
        Map<String, Double> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (k != null && v != null && Double.isFinite(v)) {
                out.put(k, v);
            }
        });
        return out;
    }

    private static double sum(Map<String, Double> m) {
        return m.values().stream().mapToDouble(Double::doubleValue).sum();
    }

    private static double log2(double x) {
        return x <= 0 ? 0.0 : Math.log(x) / Math.log(2);
    }

    private static void validateThreshold(double threshold) {
        if (!(threshold > 0 && threshold < 1)) {
            throw new IllegalArgumentException(
                    "解释力阈值必须落在 (0,1)，实际 " + threshold);
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.4g", v);
    }
}
