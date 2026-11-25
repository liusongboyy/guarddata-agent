package com.liusongboyy.guarddata.engine.check;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 枚举值集合比对。**纯函数。**
 *
 * <h2>为什么它不能套用数值判定</h2>
 *
 * <p>其余指标是"一个数 vs 一个基线"。枚举值是一个**集合**——
 * 没有"偏离几个 σ"这回事。要么出现了新取值，要么消失了某个取值。
 *
 * <h2>为什么新增比消失更值得报</h2>
 *
 * <p>两者都会报，但优先级不同：
 *
 * <ul>
 *   <li><strong>新增取值</strong>通常是问题信号：一个不该出现的状态码、
 *       一个新接入的渠道、一次口径变更。它意味着**有东西变了**</li>
 *   <li><strong>消失的取值</strong>可能是正常的：某个渠道下线、某个状态
 *       不再产生数据。但它也可能是上游漏数据——所以仍要报，只是severity 低</li>
 * </ul>
 *
 * <h2>为什么不设阈值</h2>
 *
 * <p>"新增几个算异常"没有通用答案。加 1 个值是变更，加 10 个也是变更。
 * 判定交给"有没有变化"，严重度交给"变了几个"。
 */
public final class EnumSetComparator {

    /** 比对的边界：任一期为空时不能下结论。 */
    public static final int MAX_REPORTED_VALUES = 20;

    private EnumSetComparator() {
    }

    /**
     * 比对结果。
     *
     * @param added    新增的取值（本期有、基期没有）
     * @param removed  消失的取值（基期有、本期没有）
     * @param unchanged 两期都有的取值数
     */
    public record Result(
            Set<String> added,
            Set<String> removed,
            int unchanged,
            boolean hasBaseline
    ) {
        public Result {
            added = added == null ? Set.of() : Set.copyOf(added);
            removed = removed == null ? Set.of() : Set.copyOf(removed);
        }

        /** 有没有变化。首次检测（无基期）恒为 false——那不是"没变"，是"不知道"。 */
        public boolean changed() {
            return hasBaseline && (!added.isEmpty() || !removed.isEmpty());
        }

        /** 首次检测：没有可比的历史集合。 */
        public static Result firstRun(int currentSize) {
            return new Result(Set.of(), Set.of(), currentSize, false);
        }

        /** 人话摘要。直接进判定文案。 */
        public String summarize() {
            if (!hasBaseline) {
                return "首次检测，还没有历史取值集合——本次只记录当前 " + unchanged + " 个取值";
            }
            if (added.isEmpty() && removed.isEmpty()) {
                return "取值集合未变（" + unchanged + " 个）";
            }
            List<String> parts = new ArrayList<>();
            if (!added.isEmpty()) {
                parts.add("新增 " + added.size() + " 个（" + preview(added) + "）");
            }
            if (!removed.isEmpty()) {
                parts.add("消失 " + removed.size() + " 个（" + preview(removed) + "）");
            }
            return "取值集合变化：" + String.join("，", parts);
        }
    }

    /**
     * 比对两期集合。
     *
     * @param baseline 上一次记录的取值集合；{@code null} 或空表示首次检测
     * @param current  本次查到的取值集合
     */
    public static Result compare(Set<String> baseline, Set<String> current) {
        Set<String> cur = current == null ? Set.of() : current;
        if (baseline == null || baseline.isEmpty()) {
            // **首次检测不判 PASS。** 没有历史集合时"未变化"这个结论无从谈起——
            // 报 PASS 会把一件未知的事说成已知的。调用方据此走 OBSERVING
            return Result.firstRun(cur.size());
        }

        Set<String> added = new TreeSet<>(cur);
        added.removeAll(baseline);

        Set<String> removed = new TreeSet<>(baseline);
        removed.removeAll(cur);

        Set<String> common = new LinkedHashSet<>(cur);
        common.retainAll(baseline);

        return new Result(added, removed, common.size(), true);
    }

    /**
     * 严重度：新增 1 个是 MEDIUM，新增多个或同时有消失是 HIGH。
     *
     * <p>判据不是"变了几个"的绝对值，而是**信号强度**：
     * 只多了一个取值可能是一次正常的新品类；同时出现新增与消失，
     * 更像是口径或数据来源发生了变化。
     */
    public static com.liusongboyy.guarddata.engine.incident.AnomalySeverity severityOf(
            Result r) {
        if (!r.changed()) {
            return null;
        }
        if (!r.removed().isEmpty() || r.added().size() > 1) {
            return com.liusongboyy.guarddata.engine.incident.AnomalySeverity.HIGH;
        }
        return com.liusongboyy.guarddata.engine.incident.AnomalySeverity.MEDIUM;
    }

    /** 集合的稳定序列化：排序后用分隔符拼接，用于落库与比对。 */
    public static String serialize(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        return String.join("\u001f", new TreeSet<>(values));
    }

    /** {@link #serialize} 的逆。 */
    public static Set<String> deserialize(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        return new TreeSet<>(java.util.Arrays.asList(raw.split("\u001f")));
    }

    private static String preview(Set<String> values) {
        List<String> list = new ArrayList<>(values);
        if (list.size() <= MAX_REPORTED_VALUES) {
            return String.join("、", list);
        }
        return String.join("、", list.subList(0, MAX_REPORTED_VALUES))
                + " 等 " + list.size() + " 个";
    }
}
