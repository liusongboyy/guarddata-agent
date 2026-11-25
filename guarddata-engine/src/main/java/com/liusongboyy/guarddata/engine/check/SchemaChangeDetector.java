package com.liusongboyy.guarddata.engine.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 结构变更检测：比对两次元数据快照。**纯函数。**
 *
 * <h2>为什么不走 SQL 聚合</h2>
 *
 * <p>其余指标都是"跑一条聚合 SQL 拿一个数，再和基线比"。结构变更没有数值——
 * 它比的是**列清单本身**。硬塞进数值基线会得到一个没有意义的分数，
 * 而"这张表加了什么列"必须精确说出来，不能说成"结构偏离 2.3σ"。
 *
 * <p>所以它产出的不是 {@code value}，而是一份**变更清单**，
 * 落进 {@code gd_schema_change} 表，并直接决定判定：
 * 有任何变更即 FAIL。
 *
 * <h2>只报"是否变化"不够，要说清变了什么</h2>
 *
 * <p>「表结构变了」这句话对排查没有帮助。运维要知道的是
 * 「{@code pay_amount} 从 {@code decimal(12,2)} 变成了 {@code varchar(32)}」——
 * 那往往就是数据异常的根因。
 *
 * <h2>顺序变化的判断</h2>
 *
 * <p>加列会让**其后所有列**的位置后移。如果逐列比较位置，一次加列会报
 * 十几条 ORDER_CHANGED，把真正的加列淹没。所以比对顺序时先按"列的相对次序"
 * 判断：两边都有的列，其相对顺序是否一致。不一致才报 ORDER_CHANGED。
 */
public final class SchemaChangeDetector {

    /** 列的定义。与 {@code MetaReader.ColumnMeta} 的形状一致，但不依赖那个类。 */
    public record Column(String name, String type, boolean nullable, boolean primary) {
    }

    /** 一条变更。 */
    public record Change(Kind kind, String column, String before, String after) {

        public enum Kind {
            /** 新增列。可能是一次没有人通知的 schema 迁移 */
            COLUMN_ADDED,
            /** 删列。**最危险**——依赖它的检查会从"正常"变成"一直 ERROR" */
            COLUMN_DROPPED,
            /** 类型变了。宽度变窄（varchar(64)→varchar(16)）会静默截断 */
            TYPE_CHANGED,
            /** 可空性变了。NOT NULL 加约束会让上游写入开始失败 */
            NULLABILITY_CHANGED,
            /** 列的相对顺序变了 */
            ORDER_CHANGED;

            /** 这个变更会不会让已有检查失效。 */
            public boolean breaksChecks() {
                return this == COLUMN_DROPPED || this == TYPE_CHANGED;
            }
        }

        /** 一行可读描述，直接能进告警卡片。 */
        public String describe() {
            return switch (kind) {
                case COLUMN_ADDED -> "新增列 " + column
                        + (after == null ? "" : "（" + after + "）");
                case COLUMN_DROPPED -> "删除了列 " + column
                        + (before == null ? "" : "（原 " + before + "）");
                case TYPE_CHANGED -> "列 " + column + " 的类型 " + before + " → " + after;
                case NULLABILITY_CHANGED -> "列 " + column + " 的可空性 " + before + " → " + after;
                case ORDER_CHANGED -> "列顺序变化（" + column + "）";
            };
        }
    }

    private SchemaChangeDetector() {
    }

    /**
     * 比对快照与当前。
     *
     * @param before 上次记录的快照；空表示**首次检测**，不做判定
     * @param after  当前元数据
     * @return 变更清单。空列表表示结构未变
     */
    public static List<Change> detect(List<Column> before, List<Column> after) {
        if (before == null || before.isEmpty() || after == null) {
            // 首次检测没有基准。**不能报告一切正常**——那等于说
            // "这张表结构没变"，而实际上是"我们还不知道"。
            // 调用方据此走 OBSERVING 而不是 PASS。
            return List.of();
        }

        Map<String, Column> beforeByName = index(before);
        Map<String, Column> afterByName = index(after);

        List<Change> out = new ArrayList<>();

        // 新增
        for (Column a : after) {
            if (!beforeByName.containsKey(a.name())) {
                out.add(new Change(Change.Kind.COLUMN_ADDED, a.name(), null, describeType(a)));
            }
        }

        // 删除
        for (Column b : before) {
            if (!afterByName.containsKey(b.name())) {
                out.add(new Change(Change.Kind.COLUMN_DROPPED, b.name(), describeType(b), null));
            }
        }

        // 类型与可空性
        for (Column a : after) {
            Column b = beforeByName.get(a.name());
            if (b == null) {
                continue;  // 新增列已报过
            }
            if (!typeEquals(b.type(), a.type())) {
                out.add(new Change(Change.Kind.TYPE_CHANGED, a.name(), b.type(), a.type()));
            }
            if (b.nullable() != a.nullable()) {
                out.add(new Change(Change.Kind.NULLABILITY_CHANGED, a.name(),
                        b.nullable() ? "NULL" : "NOT NULL",
                        a.nullable() ? "NULL" : "NOT NULL"));
            }
        }

        // 相对顺序：只比较**两边都存在**的列，否则一次加列会把后面全部报一遍
        List<String> commonBefore = commonOrder(before, afterByName);
        List<String> commonAfter = commonOrder(after, beforeByName);
        if (!commonBefore.equals(commonAfter)) {
            // 找出第一个错位的列，只报它——报一整串不会更有用
            String first = firstOutOfOrder(commonBefore, commonAfter);
            out.add(new Change(Change.Kind.ORDER_CHANGED, first,
                    "位置 " + (commonBefore.indexOf(first) + 1),
                    "位置 " + (commonAfter.indexOf(first) + 1)));
        }

        return List.copyOf(out);
    }

    private static Map<String, Column> index(List<Column> cols) {
        Map<String, Column> m = new LinkedHashMap<>();
        for (Column c : cols) {
            m.put(c.name(), c);
        }
        return m;
    }

    private static List<String> commonOrder(List<Column> cols, Map<String, Column> other) {
        List<String> out = new ArrayList<>();
        for (Column c : cols) {
            if (other.containsKey(c.name())) {
                out.add(c.name());
            }
        }
        return out;
    }

    private static String firstOutOfOrder(List<String> before, List<String> after) {
        for (int i = 0; i < Math.min(before.size(), after.size()); i++) {
            if (!Objects.equals(before.get(i), after.get(i))) {
                return after.get(i);
            }
        }
        return after.isEmpty() ? "" : after.get(0);
    }

    /**
     * 类型比较：忽略大小写与多余空白，但**保留精度**。
     *
     * <p>{@code decimal(12,2)} 与 {@code decimal(12,4)} 是不同的类型——
     * 后者会让金额多出两位小数，而那可能让"金额合计"对不上。
     * 只归一化大小写与空白，不动数字。
     */
    static boolean typeEquals(String a, String b) {
        return normType(a).equals(normType(b));
    }

    private static String normType(String t) {
        if (t == null) {
            return "";
        }
        return t.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
    }

    private static String describeType(Column c) {
        return c.type() + (c.nullable() ? "" : " NOT NULL");
    }
}
