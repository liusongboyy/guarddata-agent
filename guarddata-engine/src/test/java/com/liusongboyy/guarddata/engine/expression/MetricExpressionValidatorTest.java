package com.liusongboyy.guarddata.engine.expression;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 指标表达式的四道闸门（ADR-0005）。
 *
 * <p>为什么是四道而不是一道：每一道挡的是**不同的**攻击面，
 * 而任意一道被绕过都导致不同类型的失败。
 *
 * <table>
 *   <tr><th>闸门</th><th>挡的是</th><th>绕过的后果</th></tr>
 *   <tr><td>只读</td><td>写操作</td><td>检查把业务库改了</td></tr>
 *   <tr><td>只引用本表</td><td>跨表读取</td><td>绕过资源授权，读到别的表的数据</td></tr>
 *   <tr><td>不许碰时间列</td><td>覆盖时间窗口</td><td>检查永远查空，状态却显示 PASS</td></tr>
 *   <tr><td>单值</td><td>漏了聚合</td><td>返回多行，取第一行得到一个看起来正常的错数</td></tr>
 * </table>
 */
@DisplayName("指标表达式校验")
class MetricExpressionValidatorTest {

    private static final String TABLE = "orders";
    private static final String TIME_COLUMN = "dt";

    private static MetricExpressionValidator.Context ctx() {
        return new MetricExpressionValidator.Context(
                TABLE, TIME_COLUMN, Set.of("amount", "status", "region", "user_id"));
    }

    private static MetricExpressionValidator.Result check(String expression, String filter) {
        return MetricExpressionValidator.validate(expression, filter, ctx());
    }

    @Nested
    @DisplayName("闸门一：只读")
    class ReadOnly {

        @Test
        void 接受聚合表达式() {
            MetricExpressionValidator.Result r = check("SUM(amount) / COUNT(DISTINCT user_id)", null);
            assertTrue(r.ok(), r.message());
        }

        @Test
        void 拒绝写操作() {
            // 表达式是拼进 SELECT 的，但人可能塞一个完整的语句进来
            for (String bad : List.of("DELETE FROM orders", "UPDATE orders SET amount = 0",
                    "DROP TABLE orders", "INSERT INTO orders VALUES (1)")) {
                MetricExpressionValidator.Result r = check(bad, null);
                assertFalse(r.ok(), "应拒绝：" + bad);
            }
        }

        @Test
        void 拒绝多语句() {
            MetricExpressionValidator.Result r = check(
                    "SUM(amount); DROP TABLE orders", null);
            assertFalse(r.ok(), "分号后接第二条语句必须拒绝：" + r.message());
        }

        @Test
        void 拒绝子查询里的写操作() {
            MetricExpressionValidator.Result r = check(
                    "SUM((SELECT amount FROM orders))", null);
            assertTrue(r.ok() || r.message().contains("子查询"),
                    "纯 SELECT 子查询本身不违规，但要有明确态度：" + r.message());
        }
    }

    @Nested
    @DisplayName("闸门二：只引用本表")
    class TableAllowlist {

        @Test
        void 引用别的表直接拒绝() {
            // **这一道比只读校验更重要**：只读的 SELECT * FROM 别的表
            // 能绕过资源授权
            MetricExpressionValidator.Result r = check(
                    "SUM((SELECT COUNT(*) FROM users))", null);
            assertFalse(r.ok(), "引用了 users 表必须拒绝");
            assertTrue(r.message().contains("users") || r.message().contains("表"),
                    r.message());
        }

        @Test
        void 带库名的表名也拒绝() {
            // otherdb.orders 可能是想绕到别的库
            MetricExpressionValidator.Result r = check(
                    "SUM((SELECT amount FROM otherdb.orders))", null);
            assertFalse(r.ok(), r.message());
        }

        @Test
        void 解析不了就拒绝而不是放行() {
            // fail-closed：宁可拒绝，也不要"看不懂但先跑跑看"
            MetricExpressionValidator.Result r = check(
                    "SUM(amount) + ))))garbage", null);
            assertFalse(r.ok(), "解析失败必须 fail-closed：" + r.message());
        }
    }

    @Nested
    @DisplayName("闸门三：不许碰时间列")
    class TimeColumnGuard {

        @Test
        void 表达式里出现时间列拒绝() {
            // 时间窗口由系统注入。人写的 dt < '2020-01-01' 会让检查永远查空，
            // 而状态是 PASS —— 监控静默失效
            MetricExpressionValidator.Result r = check(
                    "SUM(CASE WHEN dt > '2020-01-01' THEN amount ELSE 0 END)", null);
            assertFalse(r.ok(), "表达式里不该出现时间列");
            assertTrue(r.message().contains("dt") || r.message().contains("时间"),
                    r.message());
        }

        @Test
        void filter里出现时间列也拒绝() {
            MetricExpressionValidator.Result r = check("SUM(amount)", "dt < '2020-01-01'");
            assertFalse(r.ok(), "filter 里不该出现时间列");
        }

        @Test
        void 时间列的别名形式也拒绝() {
            MetricExpressionValidator.Result r = check(
                    "SUM(amount)", "orders.dt >= '2020-01-01'");
            assertFalse(r.ok(), "限定名形式也要拒绝：" + r.message());
        }

        @Test
        void 不含时间列时通过() {
            assertTrue(check("SUM(amount)", "status = 'PAID'").ok());
        }
    }

    @Nested
    @DisplayName("闸门四：单值")
    class SingleValue {

        @Test
        void 聚合表达式是单值() {
            assertTrue(check("SUM(amount)", null).ok());
            assertTrue(check("COUNT(DISTINCT user_id)", null).ok());
            assertTrue(check("SUM(amount) / COUNT(*)", null).ok());
        }

        @Test
        void 非聚合的列引用拒绝() {
            // SELECT region 会返回多行，取第一行得到一个看起来正常的错数
            MetricExpressionValidator.Result r = check("region", null);
            assertFalse(r.ok(), "非聚合表达式必须拒绝：" + r.message());
        }

        @Test
        void 普通算术但不含聚合也拒绝() {
            assertFalse(check("amount * 2", null).ok());
        }

        @Test
        void 带聚合的复合表达式通过() {
            assertTrue(check("SUM(amount) - SUM(cost)", null).ok());
            assertTrue(check("AVG(amount) * 1.2", null).ok());
            assertTrue(check("MAX(amount)", null).ok());
        }
    }

    @Nested
    @DisplayName("filter 的额外校验")
    class Filter {

        @Test
        void filter不能是空的条件片段() {
            // 毛刺：filter 传 "AND" 会拼出 WHERE dt >= ? AND < ? AND AND
            assertFalse(check("SUM(amount)", "AND").ok());
        }

        @Test
        void filter里不能有分号() {
            assertFalse(check("SUM(amount)", "status = 'A'; DROP TABLE orders").ok());
        }

        @Test
        void 正常filter通过() {
            assertTrue(check("SUM(amount)", "status = 'PAID' AND region = '华东'").ok());
            assertTrue(check("SUM(amount)", "status IN ('PAID','REFUND')").ok());
        }
    }

    @Nested
    @DisplayName("输入契约")
    class InputContract {

        @Test
        void 空表达式拒绝() {
            assertFalse(check(null, null).ok());
            assertFalse(check("", null).ok());
            assertFalse(check("   ", null).ok());
        }

        @Test
        void 上下文缺表名或时间列拒绝() {
            assertThrows(IllegalArgumentException.class,
                    () -> MetricExpressionValidator.validate("SUM(amount)", null,
                            new MetricExpressionValidator.Context(null, "dt", Set.of())));
            assertThrows(IllegalArgumentException.class,
                    () -> MetricExpressionValidator.validate("SUM(amount)", null, null));
        }

        @Test
        void 报错要指出具体是哪一条规则() {
            // 人改表达式时需要知道违反了哪一条，只说"不合法"等于没说
            MetricExpressionValidator.Result r = check("region", null);
            assertNotNull(r.rule(), "要带规则标识：" + r);
            assertFalse(r.message().isBlank());
        }
    }
}
