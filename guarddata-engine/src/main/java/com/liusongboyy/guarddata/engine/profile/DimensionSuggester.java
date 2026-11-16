package com.liusongboyy.guarddata.engine.profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 从画像结果推出**维度候选**（ADR-0005「决定一」）。
 *
 * <h2>为什么是"候选 + 人工确认"而不是全自动</h2>
 *
 * <p>自动选错维度的后果是**看起来正确的错误归因**。如果系统自动把
 * {@code created_by}（基数 8，全是运维账号名）当维度，归因会输出
 * "张三贡献了 82% 的降幅"——一个技术痕迹被当成业务原因。
 * 这比不给归因更糟：用户会照着它去查一个不存在的问题。
 *
 * <h2>四条判据（全部来自 ADR-0005，一个都不能松）</h2>
 *
 * <table>
 *   <tr><th>判据</th><th>阈值</th><th>理由</th></tr>
 *   <tr><td>基数</td><td>2 ≤ n ≤ 50</td>
 *       <td>基数 1 没有区分度；&gt;50 时 Adtributor 会输出"所有元素变化都很小"，等于没归因</td></tr>
 *   <tr><td>非主键</td><td>排除</td><td>主键做维度的归因结果永远是"这一行变了"</td></tr>
 *   <tr><td>去重率</td><td>&lt; 50%</td><td>接近全唯一的列（订单号、用户 id）不是维度</td></tr>
 *   <tr><td>类型</td><td>排除大对象</td><td>不能 GROUP BY，且基数不可估</td></tr>
 * </table>
 */
public final class DimensionSuggester {

    /** 基数下限。1 没有区分度。 */
    static final int MIN_CARDINALITY = 2;
    /** 基数上限。ADR-0005 的 50——超过它 Adtributor 的输出等于没归因。 */
    static final int MAX_CARDINALITY = 50;
    /** 去重率上限。ADR-0005 的 50%。 */
    static final double MAX_DISTINCT_RATIO = 0.5;
    /** 默认勾选的候选个数。ADR-0005：「rank ≤ 6 的默认勾选」。 */
    static final int DEFAULT_SELECTED = 6;

    /**
     * 基数"甜区"。ADR-0005：5–20 之间优先（信息量适中）。
     */
    static final int SWEET_SPOT_LOW = 5;
    static final int SWEET_SPOT_HIGH = 20;

    /**
     * 业务词表。命中它的列名优先做维度——
     * {@code region} 与 {@code code_a} 基数相近，但只有前者是"为什么订单少了"的答案方向。
     */
    private static final Set<String> BUSINESS_WORDS = Set.of(
            "region", "area", "province", "city", "channel", "category", "type",
            "status", "state", "level", "grade", "source", "platform", "store",
            "shop", "brand", "product", "segment", "group", "class", "kind");

    private DimensionSuggester() {
    }

    /**
     * 一个维度候选。
     *
     * @param column      列名
     * @param rank        排名，从 1 开始（越小越优先）
     * @param cardinality 基数
     * @param distinctRatio 去重率
     * @param reason      人话：为什么被选（向导要展示）
     * @param defaultSelected 是否默认勾选
     */
    public record Candidate(
            String column,
            int rank,
            long cardinality,
            double distinctRatio,
            String reason,
            boolean defaultSelected
    ) {
    }

    /**
     * 判断一列是否满足维度候选的**全部**判据。
     *
     * <p>时间列会被调用方先排除（它不在 {@link ColumnProfile} 里），
     * 因为"按天拆"不是归因要的维度——那是时间窗口本身。
     */
    public static boolean isCandidate(ColumnProfile c) {
        if (c == null || !c.profiled()) {
            // 未画像不猜。猜"是候选"会让向导里出现一堆没依据的勾选项
            return false;
        }
        if (c.primaryKey()) {
            return false;
        }
        if (c.blobLike()) {
            return false;
        }
        long distinct = c.distinctCount();
        if (distinct < MIN_CARDINALITY || distinct > MAX_CARDINALITY) {
            return false;
        }
        Double ratio = c.distinctRatio();
        // ratio == null 意味着 totalRows == 0，空表没有维度可言
        return ratio != null && ratio < MAX_DISTINCT_RATIO;
    }

    /**
     * 排名。排序依据（ADR-0005 实现要点）：
     * <ol>
     *   <li>基数在 5–20 之间优先（信息量适中）</li>
     *   <li>列名命中业务词表</li>
     *   <li>基数小的优先</li>
     * </ol>
     */
    public static List<Candidate> rank(List<ColumnProfile> columns) {
        if (columns == null || columns.isEmpty()) {
            return List.of();
        }

        List<ColumnProfile> candidates = new ArrayList<>();
        for (ColumnProfile c : columns) {
            if (isCandidate(c)) {
                candidates.add(c);
            }
        }

        candidates.sort(Comparator
                .comparing((ColumnProfile c) -> !inSweetSpot(c.distinctCount()))
                .thenComparing(c -> !hitsBusinessWord(c.column()))
                .thenComparingLong(ColumnProfile::distinctCount)
                .thenComparing(ColumnProfile::column));

        List<Candidate> out = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            ColumnProfile c = candidates.get(i);
            int rank = i + 1;
            out.add(new Candidate(c.column(), rank, c.distinctCount(), c.distinctRatio(),
                    reasonOf(c), rank <= DEFAULT_SELECTED));
        }
        return out;
    }

    /**
     * 一条候选的入选理由，直接显示在向导里。
     *
     * <p>issue 02 的出口标准要求「确认页上能看出每个候选为什么被选
     * （基数、是否主键、去重率）」——所以理由里必须带数字，不能只说"适合做维度"。
     */
    static String reasonOf(ColumnProfile c) {
        return "基数 %d（%.1f%% 不重复）%s".formatted(
                c.distinctCount(), c.distinctRatio() * 100,
                hitsBusinessWord(c.column()) ? "，列名命中业务维度" : "");
    }

    static boolean inSweetSpot(long cardinality) {
        return cardinality >= SWEET_SPOT_LOW && cardinality <= SWEET_SPOT_HIGH;
    }

    /**
     * 列名是否命中业务词。
     *
     * <p>按分词判断而不是 {@code contains}：{@code category} 不该命中 {@code cat}，
     * 而 {@code order_status} 应该命中 {@code status}。
     */
    static boolean hitsBusinessWord(String column) {
        if (column == null) {
            return false;
        }
        String normalized = column.toLowerCase(Locale.ROOT)
                .replaceAll("([a-z])([A-Z])", "$1_$2");
        for (String token : normalized.split("[_\\-\\s.]+")) {
            if (!token.isEmpty() && BUSINESS_WORDS.contains(token)) {
                return true;
            }
        }
        return false;
    }
}
