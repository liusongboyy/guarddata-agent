package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.detect.DetectionSpec;
import com.liusongboyy.guarddata.engine.profile.ColumnProfile;
import com.liusongboyy.guarddata.engine.profile.DimensionSuggester;
import com.liusongboyy.guarddata.engine.profile.TableProfile;

import java.util.ArrayList;
import java.util.List;

/**
 * 从画像结果推出**建议检查**（issue 02 交付项）。
 *
 * <h2>推多少条是有讲究的</h2>
 *
 * <p>feasibility §0 把「规则配置地狱」列为产品的第一个失败形态：
 * 上线三个月、2000 条规则、80% 没人看、告警群被静音。所以这里的默认倾向是
 * **少推**——每条建议都要能回答"它能发现什么别人发现不了的问题"。
 *
 * <p>具体地：
 * <ul>
 *   <li>NOT NULL 列不推空值率（恒为 0，是永远 PASS 的噪音）</li>
 *   <li>主键不推唯一值数（与行数检查重复）</li>
 *   <li>大对象列不推空值率（要扫全表且大字段很少为空）</li>
 *   <li>低基数列不推唯一值数（8 个区域每天都是 8，等于没监控）</li>
 * </ul>
 *
 * <h2>为什么这里没有"阈值"参数</h2>
 *
 * <p>阈值属于 M5 校准（issue 06）。现在给的 {@link DetectionSpec} 全是默认值，
 * 而默认值集中在 {@code DetectionSpec.defaults()} 一处——校准时改那里，
 * 不用在这个类里追散落的数字。
 */
public final class CheckSuggester {

    /** 枚举集检查的基数上限。超过它就不是"枚举"了。 */
    static final int ENUM_MAX_CARDINALITY = 20;

    /** 唯一值数检查的去重率下限。低于它的列基数稳定，监控价值低。 */
    static final double DISTINCT_CHECK_MIN_RATIO = 0.5;

    /** 行数检查名。 */
    static final String ROW_COUNT_NAME = "表行数";

    private CheckSuggester() {
    }

    /**
     * 推导建议检查。
     *
     * @param table 表画像
     * @return 建议检查，已去重；表级检查在前
     */
    public static List<SuggestedCheck> suggest(TableProfile table) {
        if (table == null) {
            throw new IllegalArgumentException("表画像不能为空");
        }
        List<SuggestedCheck> out = new ArrayList<>();

        // ---- 表级 ----
        out.add(rowCount(table));

        if (table.hasTimeColumn()) {
            out.add(freshness(table));
        }

        // 结构变更：成本近 0，且是归因 L4（关联变更）唯一的确定性输入。
        // 到 M3 做归因时若没有积累这段历史，L4 就永远查不到东西
        out.add(schemaChange(table));

        // ---- 列级 ----
        for (ColumnProfile c : table.columns()) {
            SuggestedCheck nullRate = nullRate(table, c);
            if (nullRate != null) {
                out.add(nullRate);
            }
            SuggestedCheck distinct = distinctCount(table, c);
            if (distinct != null) {
                out.add(distinct);
            }
            SuggestedCheck enums = enumSet(table, c);
            if (enums != null) {
                out.add(enums);
            }
        }
        return out;
    }

    /**
     * 行数检查：**必须带固定下限**。
     *
     * <h2>没有下限会漏报连续断数</h2>
     *
     * <p>实测踩到：某表 11-26 断数（0 行）、11-27 仍是 0 行。
     * 第一天相对上期 -100%，判 FAIL 正确；第二天相对上期「+0.0%」，
     * 变化率无定义，于是**第二天静默了**——而连续断数比断一天更严重。
     *
     * <p>{@link VerdictEvaluator} 现在对"上期为 0"明确不判定（不猜业务语义），
     * 所以兜底必须在这里：行数为 0 是业务上绝对的错误，
     * 不是"统计上偏了一点"。它作为硬约束排在动态判定之前，
     * 冷启动期（还没有 8 个历史点）也能立即生效。
     *
     * <h2>为什么下限是 1 而不是一个"合理行数"</h2>
     *
     * <p>不同表的正常分区行数差几个数量级（几百 vs 几千万），
     * 任何具体数字都会在某些表上错。而 {@code 1} 是唯一对所有表
     * 都成立的边界：分区一行都没有，只能是上游没产出或任务失败。
     *
     * <p>"行数比平时少很多"该由动态基线（z）负责——那是统计判断，
     * 需要历史；而"一行都没有"是确定性判断，不需要历史。
     *
     * <h2>下限为什么是 1 而不是 0</h2>
     *
     * <p>判定用的是 {@code current < lower}（严格小于）。写 0 的话
     * {@code 0 < 0} 为假，**恰好漏掉唯一该抓的那个值**。写 1 则
     * {@code 0 < 1} 成立。这是实测出来的：第一版写 0.0，
     * 空分区依然判 OBSERVING。
     */
    private static SuggestedCheck rowCount(TableProfile table) {
        return new SuggestedCheck(
                ROW_COUNT_NAME,
                MetricType.ROW_COUNT,
                null,
                timeRangeCaliber(table, "统计一个分区内的全部行数"),
                DetectionSpec.countLower().withFixedBounds(null, 1.0),
                "行");
    }

    /**
     * 数据延迟：**必须带固定上限**。
     *
     * <p>理由与行数下限相同：动态基线要 ≥8 个历史点，而"延迟两天"
     * 是新接入表最该立刻发现的问题。上限的取值依据见
     * {@link DetectionSpec#freshnessUpper()}。
     */
    private static SuggestedCheck freshness(TableProfile table) {
        return new SuggestedCheck(
                "数据延迟",
                MetricType.FRESHNESS,
                table.timeColumn(),
                "目标分区结束时间减去 %s 列的最大值，单位秒。以业务时间而非当前时间为基准"
                        .formatted(table.timeColumn()),
                DetectionSpec.freshnessUpper(),
                "秒");
    }

    private static SuggestedCheck schemaChange(TableProfile table) {
        return new SuggestedCheck(
                "结构变更",
                MetricType.SCHEMA_CHANGE,
                null,
                "比对列清单（名、类型、顺序）。任一项变化即触发，不做数值判定",
                // 结构变更没有数值基线，判定走 FIXED 模式的"有任何变更即 FAIL"
                DetectionSpec.defaults(),
                null);
    }

    /**
     * 空值率。
     *
     * @return 不该推时为 {@code null}
     */
    private static SuggestedCheck nullRate(TableProfile table, ColumnProfile c) {
        // NOT NULL 列：恒为 0，永远 PASS，纯噪音
        if (!c.nullable()) {
            return null;
        }
        // 大对象：要扫全表且大字段很少为空
        if (c.blobLike()) {
            return null;
        }
        return new SuggestedCheck(
                "空值率-" + c.column(),
                MetricType.NULL_RATE,
                c.column(),
                "COUNT(* ) 分母，%s IS NULL 为分子的占比，限定单分区".formatted(c.column()),
                DetectionSpec.ratioUpper(),
                "%");
    }

    /**
     * 唯一值数。
     *
     * @return 不该推时为 {@code null}
     */
    private static SuggestedCheck distinctCount(TableProfile table, ColumnProfile c) {
        // 主键：唯一值数恒等于行数，与行数检查完全重复
        if (c.primaryKey()) {
            return null;
        }
        if (c.blobLike()) {
            return null;
        }
        // 低基数：8 个区域每天都是 8，监控它等于没监控。
        // 低基数列改推枚举集检查（见 enumSet）
        Double ratio = c.distinctRatio();
        if (ratio == null || ratio < DISTINCT_CHECK_MIN_RATIO) {
            return null;
        }
        return new SuggestedCheck(
                "唯一值数-" + c.column(),
                MetricType.DISTINCT_COUNT,
                c.column(),
                "COUNT(DISTINCT %s)，限定单分区".formatted(c.column()),
                DetectionSpec.defaults(),
                "个");
    }

    /**
     * 枚举值集合。基数 ≤ 20 才推。
     *
     * @return 不该推时为 {@code null}
     */
    private static SuggestedCheck enumSet(TableProfile table, ColumnProfile c) {
        if (c.primaryKey() || c.blobLike()) {
            return null;
        }
        // **数值列不做枚举检查。** 金额、数量这类列的"取值集合"没有业务含义：
        // 今天是 {100,200,300}，明天多一笔 {100,200,300,400} 是正常业务，
        // 而检查会把它报成"枚举值集合发生变化"。枚举适用于状态、类型、渠道这类离散标签。
        if (isNumeric(c.dataType())) {
            return null;
        }
        if (!c.profiled()) {
            return null;
        }
        long distinct = c.distinctCount();
        if (distinct < 2 || distinct > ENUM_MAX_CARDINALITY) {
            return null;
        }
        return new SuggestedCheck(
                "枚举值-" + c.column(),
                MetricType.ENUM_SET,
                c.column(),
                "取 %s 的 DISTINCT 取值集合，与历史集合比对。出现新取值即触发"
                        .formatted(c.column()),
                DetectionSpec.defaults(),
                null);
    }

    /** 数值类型。这些列的"枚举"没有业务含义。 */
    static boolean isNumeric(String dataType) {
        if (dataType == null || dataType.isBlank()) {
            return false;
        }
        String t = dataType.toLowerCase(java.util.Locale.ROOT);
        return t.contains("int") || t.contains("decimal") || t.contains("numeric")
                || t.contains("float") || t.contains("double") || t.contains("real")
                || t.contains("bigint") || t.contains("smallint") || t.contains("tinyint");
    }

    private static String timeRangeCaliber(TableProfile table, String what) {
        if (!table.hasTimeColumn()) {
            return what + "。本表未声明时间列（快照表），每次全量扫描";
        }
        return what + "。时间范围按 %s 列左闭右开，由系统注入，不可覆盖"
                .formatted(table.timeColumn());
    }
}
