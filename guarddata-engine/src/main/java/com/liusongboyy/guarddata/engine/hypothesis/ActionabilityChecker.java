package com.liusongboyy.guarddata.engine.hypothesis;

import com.liusongboyy.guarddata.engine.attribution.AttributionPlan;

import java.util.List;
import java.util.Locale;

/**
 * 建议排查方向的可操作性校验。**纯函数。**
 *
 * <h2>为什么必须校验这个</h2>
 *
 * <p>模型很擅长写「建议加强数据监控」「建议关注上游质量」这类话——
 * 读起来像建议，实际上**没有任何人可以据此行动**。而一条不可执行的建议
 * 比没有建议更糟：它占掉了页面上的位置，让人觉得系统已经说完了。
 *
 * <p>判据（需求 F6.5）：必须命中具体对象之一——
 * <b>表名 / 检查名 / 列名 / 时间窗</b>。
 *
 * <h2>为什么是"命中任一"而不是"命中全部"</h2>
 *
 * <p>「查 11-13 华东区直营的定价配置」只命中了时间窗与维度取值，
 * 但它是完全可执行的。要求更多只会把好的建议也拒掉。
 */
public final class ActionabilityChecker {

    /** 这些词出现在"建议"里等于没建议。命中即拒。 */
    private static final List<String> VAGUE_PHRASES = List.of(
            "加强监控", "加强数据监控", "持续关注", "密切关注", "及时关注",
            "提高数据质量", "优化流程", "进一步排查", "深入分析",
            "建议排查", "请注意", "值得注意");

    private ActionabilityChecker() {
    }

    /**
     * 校验一条建议。
     *
     * @param advice   建议文字
     * @param context  可用的具体对象（表名、列名、维度取值、检查名）
     * @return 拒绝原因；null 表示通过
     */
    public static String check(String advice, Context context) {
        if (advice == null || advice.isBlank()) {
            return "建议为空";
        }
        String a = advice.toLowerCase(Locale.ROOT);

        // **先查套话，再查有没有具体对象。**
        //
        // 反过来的话，「华东贡献了 82% 的变化，建议加强数据监控」会因为
        // 句子里恰好有「华东」而被放行——但那个华东是**结论部分**的，
        // 而建议部分完全没有落点。实测踩到：这类句子被当成了合格建议。
        //
        // 判据：套话词出现在句子里，且**它周围没有具体对象**，
        // 才算不可执行。简化成"出现套话且整句不含任何动作性落点"。
        for (String vague : VAGUE_PHRASES) {
            if (a.contains(vague)) {
                return "建议含套话「" + vague + "」，没有指向具体表/列/维度/时间窗的动作";
            }
        }

        if (!context.hitsAnything(a)) {
            return "建议里没有具体对象（表名/列名/维度/时间窗），无法据此行动";
        }
        return null;
    }

    /**
     * 可用的具体对象。
     *
     * @param tableName  物理表名
     * @param tableLabel 表的显示名
     * @param checkName  检查名
     * @param columnName 列名；表级检查为 null
     * @param dimensionValues 维度取值（如 华东、直营）
     * @param timeWindow 时间窗（如 11-13、2026-11-13）
     */
    public record Context(
            String tableName,
            String tableLabel,
            String checkName,
            String columnName,
            List<String> dimensionValues,
            List<String> timeWindow
    ) {
        public Context {
            dimensionValues = dimensionValues == null ? List.of() : List.copyOf(dimensionValues);
            timeWindow = timeWindow == null ? List.of() : List.copyOf(timeWindow);
        }

        /** 从归因计划里提取。表名之外的具体对象只有维度和列名。 */
        public static Context of(String tableName, String tableLabel, String checkName,
                                 String columnName, AttributionPlan plan,
                                 List<String> timeWindow) {
            List<String> dims = new java.util.ArrayList<>();
            if (plan != null && plan.dimensions() != null) {
                plan.dimensions().forEach(d -> dims.add(d.column()));
            }
            return new Context(tableName, tableLabel, checkName, columnName, dims, timeWindow);
        }

        boolean hitsAnything(String lowerAdvice) {
            return contains(lowerAdvice, tableName)
                    || contains(lowerAdvice, tableLabel)
                    || contains(lowerAdvice, checkName)
                    || contains(lowerAdvice, columnName)
                    || dimensionValues.stream().anyMatch(v -> contains(lowerAdvice, v))
                    || timeWindow.stream().anyMatch(v -> contains(lowerAdvice, v));
        }

        private static boolean contains(String haystack, String needle) {
            return needle != null && !needle.isBlank()
                    && haystack.contains(needle.toLowerCase(Locale.ROOT));
        }
    }
}
