package com.liusongboyy.guarddata.service.check;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 试跑的关键行为。
 *
 * <p>这里不测"能不能查到数据"（那要真库，属于集成测试），
 * 测的是**试跑与正式执行在语义上的差异**：失败要当结果返回，
 * 而错误要翻译成配置者能行动的话。
 */
@DisplayName("试跑")
class CheckTryRunServiceTest {

    @Nested
    @DisplayName("错误翻译成下一步动作")
    class Hints {

        @Test
        @DisplayName("★ ES 不支持 TIMESTAMPDIFF 时，指出这是库的限制而非语法错")
        void explainsUnsupportedFunction() {
            // 实测：ES 6.8.6 对 TIMESTAMPDIFF(SECOND, ...) 报
            // `Unknown column [SECOND]`——它把单位当成了列名
            String hint = CheckTryRunService.hintFor(
                    "ES 返回 HTTP 400：Found 1 problem(s)\nline 1:22: Unknown column [SECOND]");

            assertNotNull(hint);
            assertTrue(hint.contains("不支持"), hint);
            assertTrue(hint.contains("Elasticsearch"), "要说清是哪个库的限制：" + hint);
            // 必须给出可用的替代，否则用户只知道"不行"却不知道"那怎么办"
            assertTrue(hint.contains("SUM") || hint.contains("COALESCE"), hint);
        }

        @Test
        @DisplayName("未知列 → 提示查列清单，并点出 ES 的 .keyword 坑")
        void explainsUnknownColumn() {
            String hint = CheckTryRunService.hintFor("Unknown column [store_code]");
            assertNotNull(hint);
            assertTrue(hint.contains("列名不存在"), hint);
            assertTrue(hint.contains(".keyword"), "ES 的 text 字段是个高发的坑：" + hint);
        }

        @Test
        @DisplayName("语法错 → 提醒只能写聚合片段，不是完整 SELECT")
        void explainsSyntax() {
            String hint = CheckTryRunService.hintFor(
                    "line 1:8: mismatched input 'SELECT' expecting ...");
            assertNotNull(hint);
            assertTrue(hint.contains("聚合片段"), hint);
        }

        @Test
        @DisplayName("索引不存在 → 指向日期展开算错索引名")
        void explainsMissingIndex() {
            String hint = CheckTryRunService.hintFor("index_not_found_exception: no such index");
            assertNotNull(hint);
            assertTrue(hint.contains("索引"), hint);
        }

        @Test
        @DisplayName("认不出的错误不编原因")
        void unknownErrorGetsNoHint() {
            // 编一个错误解释比没有解释更糟：用户会照着错误的方向排查
            assertNull(CheckTryRunService.hintFor("some completely unrelated failure"));
            assertNull(CheckTryRunService.hintFor(null));
        }
    }

    @Nested
    @DisplayName("结果形状")
    class ResultShape {

        @Test
        @DisplayName("成功时 error 与 hint 都是 null")
        void successHasNoError() {
            var r = new CheckTryRunService.TryResult(
                    true, 123.0, "SELECT 1", 12L, null, null);
            assertTrue(r.ok());
            assertNull(r.error());
            assertNull(r.hint());
            assertEquals(123.0, r.value());
        }

        @Test
        @DisplayName("失败时 ok=false 且带 error（不是抛异常）")
        void failureIsAResult() {
            // 试跑的核心语义：失败是**结果**，不是异常。
            // 抛出去会被全局处理器变成通用 500，前端只能显示"服务异常"
            var r = new CheckTryRunService.TryResult(
                    false, null, "SELECT 1", 5L, "Unknown column [x]", "列名不存在");
            assertFalse(r.ok());
            assertEquals("Unknown column [x]", r.error());
            assertNotNull(r.hint());
        }
    }
}
