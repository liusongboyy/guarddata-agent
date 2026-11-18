package com.liusongboyy.guarddata.engine.datasource;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按时间滚动生成的索引名。**纯函数。**
 *
 * <h2>为什么需要它</h2>
 *
 * <p>ES 的实际用法里，一张"表"通常不是一个索引，而是一串按时间滚动的索引。
 * 实测一个生产集群（3347 个业务索引）的命名模式：
 *
 * <pre>
 * sk_traffic_pos_day_20250801                     ← 日，2000+ 个
 * sk_traffic_kfk_pos_week_202520                  ← 周，300+ 个
 * sk_menber_account_info_2026_09_01               ← 日，带分隔符
 * sk_organization_member_metrics_daily_20250829   ← 日
 * filebeat-6.8.6-2026.09.02                       ← 日，点分隔
 * </pre>
 *
 * <p>如果接入时只能选一个具体索引，监控就永远只在看那一天。
 * 而监控要回答的是「今天这批数据有没有问题」——它必须能按业务时间定位。
 *
 * <h2>两条路，按索引里有没有时间列选</h2>
 *
 * <table>
 *   <tr><th>模式</th><th>适用</th><th>实测</th></tr>
 *   <tr><td>{@link Kind#WILDCARD}</td>
 *       <td>索引里有 date 类型的时间列</td>
 *       <td>{@code sk_traffic_pos_day_*} + {@code biz_date} 过滤 → 188 万行（只扫一天）</td></tr>
 *   <tr><td>{@link Kind#DATED}</td>
 *       <td>索引里**没有**时间列，只能靠索引名</td>
 *       <td>{@code sk_traffic_kfk_pos_week_*} 有 1.1 亿行但无 date 字段</td></tr>
 * </table>
 *
 * <p>通配符优先：它让 ES 按索引名做索引级裁剪，且不怕日期算错
 * （算错就是查一个不存在的索引，返回 0 行而不报错——那是最难查的失败形态）。
 *
 * <h2>但通配符有个前提</h2>
 *
 * <p><b>索引里必须有一个可用于范围过滤的时间列。</b>纯按周/月分表、
 * 索引内没有时间字段的场景只能用 {@link Kind#DATED}。
 */
public record EsIndexPattern(Kind kind, String template, String dateFormat) {

    /** 日期段的占位符。 */
    public static final String DATE_PLACEHOLDER = "{date}";

    /**
     * 模式的类型。
     */
    public enum Kind {
        /**
         * 通配符：{@code prefix_*}。检查时原样使用，靠时间列过滤。
         */
        WILDCARD,
        /**
         * 按日期展开：{@code prefix_{date}}。检查时把 {@code {date}}
         * 替换成目标业务时间按 {@code dateFormat} 格式化的结果。
         */
        DATED;

        public static Kind of(String raw) {
            if (raw == null || raw.isBlank()) {
                return WILDCARD;
            }
            String k = raw.trim().toUpperCase(Locale.ROOT);
            return switch (k) {
                case "WILDCARD", "STAR" -> WILDCARD;
                case "DATED", "DATE" -> DATED;
                default -> throw new IllegalArgumentException(
                        "未知的索引模式类型：" + raw + "；可选 WILDCARD / DATED");
            };
        }
    }

    public EsIndexPattern {
        if (kind == null) {
            throw new IllegalArgumentException("索引模式的类型不能为空");
        }
        if (template == null || template.isBlank()) {
            throw new IllegalArgumentException("索引模式的模板不能为空");
        }
        if (kind == Kind.WILDCARD && !template.contains("*")) {
            throw new IllegalArgumentException(
                    "WILDCARD 模式的模板必须包含 *：" + template + "（写成 prefix_* 的形式）");
        }
        if (kind == Kind.DATED) {
            if (!template.contains(DATE_PLACEHOLDER)) {
                throw new IllegalArgumentException(
                        "DATED 模式的模板必须包含 " + DATE_PLACEHOLDER + "：" + template);
            }
            if (dateFormat == null || dateFormat.isBlank()) {
                // 格式串不能留空：留空的后果是运行时用默认格式，
                // 而那会安静地查错索引（返回 0 行，不报错）
                throw new IllegalArgumentException(
                        "DATED 模式必须给出日期格式（如 yyyyMMdd / yyyyww / yyyy_MM_dd）");
            }
        }
    }

    /** 通配符模式。 */
    public static EsIndexPattern wildcard(String prefixWithStar) {
        String p = prefixWithStar.endsWith("*") ? prefixWithStar : prefixWithStar + "*";
        return new EsIndexPattern(Kind.WILDCARD, p, null);
    }

    /** 按日展开（{@code yyyyMMdd}）。 */
    public static EsIndexPattern daily(String prefix) {
        return new EsIndexPattern(Kind.DATED, prefix + "_" + DATE_PLACEHOLDER, "yyyyMMdd");
    }

    /** 按周展开（ISO 年周 {@code yyyyww}）。 */
    public static EsIndexPattern weekly(String prefix) {
        return new EsIndexPattern(Kind.DATED, prefix + "_" + DATE_PLACEHOLDER, "yyyyww");
    }

    /**
     * 算出某个业务时间对应的索引名。
     *
     * @param date 业务时间
     * @return 具体索引名；通配符模式原样返回模板
     */
    public String resolve(LocalDate date) {
        if (date == null) {
            throw new IllegalArgumentException("业务时间不能为空");
        }
        if (kind == Kind.WILDCARD) {
            return template;
        }
        return template.replace(DATE_PLACEHOLDER, format(date));
    }

    /**
     * 按格式串格式化日期。
     *
     * <p><b>{@code yyyyww} 里的周必须用 ISO 周</b>（{@link IsoFields#WEEK_OF_WEEK_BASED_YEAR}）：
     * Java 的 {@code DateTimeFormatter} 里小写 {@code w} 是"周"，而
     * {@code yyyy} 是日历年。跨年周（如 2025-12-29 属于 2026 年第 1 周）上
     * 两者会不一致，算出的索引名是错的——而错索引名返回 0 行，不报错。
     *
     * <p>所以周格式单独处理，不走 {@code DateTimeFormatter}。
     */
    String format(LocalDate date) {
        if ("yyyyww".equalsIgnoreCase(dateFormat)) {
            int weekYear = date.get(IsoFields.WEEK_BASED_YEAR);
            int week = date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            return "%d%02d".formatted(weekYear, week);
        }
        return DateTimeFormatter.ofPattern(dateFormat, Locale.ROOT).format(date);
    }

    /** 供 UI 展示。 */
    public String describe() {
        return kind == Kind.WILDCARD
                ? "通配符：" + template
                : "按日期展开：" + template + "（格式 " + dateFormat + "）";
    }

    /**
     * 给一个**建议**的通配符形式。
     *
     * <h2>它只是建议，不是推断</h2>
     *
     * <p>曾经写过一个"从索引名推断日期格式"的 {@code infer}，
     * 结果被真实命名打败：本集群里同时存在
     * {@code _day_20250801}、{@code _2026_09_01}、{@code -2026.09.02}
     * 三种分隔符，还会混用（{@code filebeat-6.8.6-2026.09.02} 的前缀分隔符是
     * {@code -}、日期内部是 {@code .}）。
     *
     * <p>而推断错的代价很高：模式不对 → 查不到索引 → **返回 0 行，不报错**。
     * 那是本产品最忌讳的失败形态。
     *
     * <p>所以改成：系统给一个"剥掉末尾日期段"的建议，**人在界面上确认或改写**。
     * 判断权在人手里，代码不猜。
     *
     * <h2>它会剥过头</h2>
     *
     * <p>{@code filebeat-6.8.6-2026.09.02} 里的 {@code 6.8.6} 也是
     * "数字+分隔符"的形状，于是被一直剥到 {@code filebeat-*}。
     * 而 {@code filebeat-*} 会匹配到别的 filebeat 系列。
     *
     * <p>这个缺陷**不该在代码里修**：修它需要知道"哪一段是日期"，
     * 而那是不可靠的推理（本集群里就有三种日期格式并存）。
     * 正确做法是把它当建议，界面上让人看到并改写。
     *
     * @return 建议的通配符；推不出来时返回原名加 {@code *}
     */
    public static String suggestWildcard(String indexName) {
        if (indexName == null || indexName.isBlank()) {
            return "";
        }
        // 从末尾剥掉连续的"数字与该数字之间的分隔符"
        int end = indexName.length();
        while (end > 0) {
            char c = indexName.charAt(end - 1);
            if (Character.isDigit(c)) {
                end--;
                continue;
            }
            // 数字之间的分隔符也剥掉，但**只在后面还是数字时**剥
            if ((c == '_' || c == '.' || c == '-') && end < indexName.length()
                    && Character.isDigit(indexName.charAt(end - 2 < 0 ? 0 : end - 2))) {
                end--;
                continue;
            }
            break;
        }
        // 剥完若末尾是分隔符（前缀与日期段之间的那个），保留它再补 *
        String prefix = indexName.substring(0, end);
        if (prefix.isEmpty()) {
            return indexName + "*";
        }
        char last = prefix.charAt(prefix.length() - 1);
        return (last == '_' || last == '.' || last == '-')
                ? prefix + "*" : prefix + "_*";
    }
}
