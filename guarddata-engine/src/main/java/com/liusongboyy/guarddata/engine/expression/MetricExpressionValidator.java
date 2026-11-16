package com.liusongboyy.guarddata.engine.expression;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.util.TablesNamesFinder;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 指标表达式的四道闸门（ADR-0005）。**纯函数。**
 *
 * <p>表达式是**人写的 SQL 片段**，由系统拼进完整查询：
 *
 * <pre>
 * SELECT &lt;expression&gt; AS v FROM `orders`
 * WHERE `dt` &gt;= ? AND `dt` &lt; ?        -- 系统注入，人不能覆盖
 *   AND (&lt;filter&gt;)                     -- 人的过滤条件
 * </pre>
 *
 * <h2>为什么是四道而不是一道</h2>
 *
 * <table>
 *   <tr><th>闸门</th><th>挡的是</th><th>绕过的后果</th></tr>
 *   <tr><td>只读</td><td>写操作</td><td>检查把业务库改了</td></tr>
 *   <tr><td>只引用本表</td><td>跨表读取</td><td>绕过资源授权</td></tr>
 *   <tr><td>不许碰时间列</td><td>覆盖时间窗口</td><td>检查永远查空，状态却 PASS</td></tr>
 *   <tr><td>单值</td><td>漏了聚合</td><td>多行取第一行，得到一个看起来正常的错数</td></tr>
 * </table>
 *
 * <h2>fail-closed</h2>
 *
 * <p>解析不了就拒绝。宁可让用户改写成简单表达式，也不要"看不懂但先跑跑看"——
 * 后者的失败方向不可预测，而前者只是麻烦。
 */
public final class MetricExpressionValidator {

    /** 规则标识。报错时带上它，前端可以据此给不同的修复提示。 */
    public enum Rule {
        /** 不是单条只读语句。 */
        READ_ONLY,
        /** 引用了本表之外的表。 */
        TABLE_ALLOWLIST,
        /** 碰了系统管理的时间列。 */
        TIME_COLUMN,
        /** 表达式不是单值（漏了聚合）。 */
        SINGLE_VALUE,
        /** 语法解析失败。 */
        UNPARSEABLE
    }

    /**
     * 校验上下文。
     *
     * @param tableName  检查所属的表名（引用里唯一允许的表）
     * @param timeColumn 系统管理的时间列名；出现即拒绝
     * @param columns    该表的列名（小写），供将来做列级校验；当前未强制
     */
    public record Context(String tableName, String timeColumn, Set<String> columns) {
        public Context {
            if (tableName == null || tableName.isBlank()) {
                throw new IllegalArgumentException("校验上下文必须带表名");
            }
            if (timeColumn == null || timeColumn.isBlank()) {
                throw new IllegalArgumentException(
                        "校验上下文必须带时间列——否则第三道闸门无从判定，"
                                + "而它会静默放行人写的时间条件");
            }
            columns = columns == null ? Set.of() : Set.copyOf(columns);
        }
    }

    /**
     * 校验结果。
     *
     * @param ok     是否通过
     * @param rule   未通过时的规则；通过时为 null
     * @param message 人话说明，**会展示给写表达式的人**
     */
    public record Result(boolean ok, Rule rule, String message) {

        /** 通过。名字避开 {@code ok()}——record 的 {@code ok} 组件已经有同名存取方法。 */
        public static Result pass() {
            return new Result(true, null, "");
        }

        public static Result fail(Rule rule, String message) {
            return new Result(false, rule, message);
        }
    }

    private MetricExpressionValidator() {
    }

    /**
     * 校验表达式与过滤条件。
     *
     * @param expression 人写的 SQL 片段，如 {@code SUM(amount) / COUNT(DISTINCT user_id)}
     * @param filter     人的过滤条件，如 {@code status = 'PAID'}；可为 null
     * @param ctx        上下文
     * @throws IllegalArgumentException 上下文为 null 或缺关键字段
     */
    public static Result validate(String expression, String filter, Context ctx) {
        if (ctx == null) {
            throw new IllegalArgumentException("校验上下文不能为空");
        }
        if (expression == null || expression.isBlank()) {
            return Result.fail(Rule.READ_ONLY, "指标表达式不能为空");
        }

        // ── 闸门一：只读 + 单条语句 ──
        Result readOnly = checkReadOnly(expression);
        if (!readOnly.ok()) {
            return readOnly;
        }
        if (filter != null && !filter.isBlank()) {
            Result f = checkFilterSyntax(filter);
            if (!f.ok()) {
                return f;
            }
        }

        // ── 闸门三：不许碰时间列（在解析前做字符串检查：更快且更保守）──
        Result time = checkNoTimeColumn(expression, filter, ctx);
        if (!time.ok()) {
            return time;
        }

        // ── 闸门二：只引用本表 ──
        // 表达式本身通常不含 FROM，但可能塞子查询。包一层 SELECT 才能解析
        Result tables = checkTables(expression, ctx);
        if (!tables.ok()) {
            return tables;
        }

        // ── 闸门四：单值 ──
        return checkSingleValue(expression);
    }

    // ── 闸门一 ──

    private static Result checkReadOnly(String expression) {
        String normalized = expression.trim().toLowerCase(Locale.ROOT);
        // 分号：结尾的单个分号允许，中间的不允许
        String withoutTrailing = normalized.replaceAll(";\\s*$", "");
        if (withoutTrailing.contains(";")) {
            return Result.fail(Rule.READ_ONLY, "表达式不能包含多条语句（分号）");
        }
        // 首关键字检查：表达式片段通常以函数名开头（SUM/COUNT/...），
        // 而以 select 开头的也允许（子查询）
        for (String forbidden : List.of("insert", "update", "delete", "drop", "alter",
                "truncate", "create", "grant", "revoke", "call", "exec", "merge")) {
            if (withoutTrailing.startsWith(forbidden)) {
                return Result.fail(Rule.READ_ONLY,
                        "表达式不能是写操作（" + forbidden.toUpperCase(Locale.ROOT) + "），只允许只读计算");
            }
        }
        return Result.pass();
    }

    private static Result checkFilterSyntax(String filter) {
        String trimmed = filter.trim();
        if (trimmed.replaceAll(";\\s*$", "").contains(";")) {
            return Result.fail(Rule.READ_ONLY, "过滤条件不能包含多条语句（分号）");
        }
        // 只有 AND / OR 之类连接词 = 残缺的条件。拼进去会得到 "AND AND"
        if (trimmed.matches("(?i)^(and|or|where)$")) {
            return Result.fail(Rule.READ_ONLY,
                    "过滤条件不完整：「" + trimmed + "」不是有效的 SQL 条件");
        }
        // 用一次 SELECT 包一层验证语法
        try {
            CCJSqlParserUtil.parse("SELECT 1 FROM t WHERE (" + trimmed + ")");
        } catch (Exception e) {
            return Result.fail(Rule.UNPARSEABLE,
                    "过滤条件不是合法的 SQL 条件：" + firstLine(e.getMessage()));
        }
        return Result.pass();
    }

    // ── 闸门二 ──

    private static Result checkTables(String expression, Context ctx) {
        Set<String> referenced;
        try {
            // 包装成完整语句才能解析出表引用
            referenced = TablesNamesFinder.findTables("SELECT " + expression);
        } catch (Exception e) {
            // 解析不了就拒绝：见类注释的 fail-closed
            return Result.fail(Rule.UNPARSEABLE,
                    "表达式无法解析为 SQL：" + firstLine(e.getMessage())
                            + "。请改写为简单的聚合表达式，如 SUM(col) / COUNT(*)");
        }
        String allowed = normalize(ctx.tableName());
        for (String raw : referenced) {
            String name = normalize(raw);
            if (name.isEmpty()) {
                continue;
            }
            if (name.contains(".")) {
                return Result.fail(Rule.TABLE_ALLOWLIST,
                        "表达式不要给表名加库名前缀，只能引用本表 " + ctx.tableName()
                                + "。被拒绝的是：" + raw);
            }
            if (!name.equals(allowed)) {
                return Result.fail(Rule.TABLE_ALLOWLIST,
                        "表达式只能引用本表「" + ctx.tableName() + "」，但引用了「" + raw
                                + "」。" + "跨表读取会绕过资源授权");
            }
        }
        return Result.pass();
    }

    // ── 闸门三 ──

    private static Result checkNoTimeColumn(String expression, String filter, Context ctx) {
        String timeColumn = ctx.timeColumn().toLowerCase(Locale.ROOT);
        // 用词边界匹配，避免 dt 命中 dt_created 这类
        String pattern = "(?i)(?<![a-z0-9_])" + java.util.regex.Pattern.quote(timeColumn)
                + "(?![a-z0-9_])";
        if (java.util.regex.Pattern.compile(pattern).matcher(expression).find()) {
            return Result.fail(Rule.TIME_COLUMN, timeColumnViolation(ctx));
        }
        if (filter != null && java.util.regex.Pattern.compile(pattern).matcher(filter).find()) {
            return Result.fail(Rule.TIME_COLUMN, timeColumnViolation(ctx));
        }
        return Result.pass();
    }

    private static String timeColumnViolation(Context ctx) {
        return "表达式或过滤条件里不能出现时间列「" + ctx.timeColumn()
                + "」。时间范围由系统按检查计划注入——"
                + "人写的 dt < '2020-01-01' 会让检查永远查空，而状态显示 PASS，"
                + "等于监控静默失效";
    }

    // ── 闸门四 ──

    /**
     * 单值检查。
     *
     * <p>用"表达式里是否至少有一个聚合函数"判定，而不是试跑看返回几行：
     * 试跑需要真库、要 30 秒，而保存时就要给出结论。
     * 试跑是第二道真正的验证（见 service 的试跑接口）。
     *
     * <p>只检查最外层：{@code SUM(amount) / COUNT(*)} 的外层没有聚合函数，
     * 但两个子表达式都有——所以递归找，只要**任意位置**有聚合就算通过。
     */
    private static Result checkSingleValue(String expression) {
        String lower = expression.toLowerCase(Locale.ROOT);
        boolean hasAggregate = AGGREGATES.stream().anyMatch(lower::contains);
        if (!hasAggregate) {
            return Result.fail(Rule.SINGLE_VALUE,
                    "表达式必须包含聚合函数（如 SUM / COUNT / AVG / MAX / MIN）。"
                            + "非聚合表达式会返回多行，而取第一行会得到一个看起来正常的错数");
        }
        return Result.pass();
    }

    /** 视为聚合的关键字。 */
    private static final List<String> AGGREGATES = List.of(
            "sum(", "count(", "avg(", "max(", "min(", "stddev", "variance",
            "group_concat(", "any_value(");

    private static String normalize(String tableName) {
        return tableName == null ? ""
                : tableName.trim().toLowerCase(Locale.ROOT)
                        .replace("`", "").replace("\"", "");
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int nl = message.indexOf('\n');
        return nl < 0 ? message : message.substring(0, nl);
    }

    /** 供测试与文档：当前加载的规则清单。 */
    public static List<Rule> rules() {
        return List.of(Rule.values());
    }

    /** 供诊断：把被引用的表名格式化出来。 */
    static String describeTables(Set<String> tables) {
        return new TreeSet<>(tables).toString();
    }
}
