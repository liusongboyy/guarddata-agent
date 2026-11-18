package com.liusongboyy.guarddata.engine.datasource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 按时间滚动的索引名。
 *
 * <p>用例全部取真实生产集群（3347 个业务索引）的命名。
 */
@DisplayName("ES 索引模式")
class EsIndexPatternTest {

    @Nested
    @DisplayName("通配符")
    class Wildcard {

        @Test
        void 原样返回模板() {
            EsIndexPattern p = EsIndexPattern.wildcard("sk_traffic_pos_day_*");
            assertEquals("sk_traffic_pos_day_*", p.resolve(LocalDate.of(2025, 8, 1)));
        }

        @Test
        void 没写星号时补一个() {
            // prefix* 与 prefix_* 都是合法通配符。**不替用户加下划线**：
            // prefix* 会同时匹配 prefix_other，而那可能是另一张表
            assertEquals("sk_traffic_pos_day*",
                    EsIndexPattern.wildcard("sk_traffic_pos_day").template());
        }
    }

    @Nested
    @DisplayName("按日期展开")
    class Dated {

        @Test
        void 日粒度() {
            assertEquals("sk_traffic_pos_day_20250801",
                    EsIndexPattern.daily("sk_traffic_pos_day")
                            .resolve(LocalDate.of(2025, 8, 1)));
        }

        @Test
        void 周粒度用ISO周() {
            assertEquals("sk_traffic_kfk_pos_week_202520",
                    EsIndexPattern.weekly("sk_traffic_kfk_pos_week")
                            .resolve(LocalDate.of(2025, 5, 12)));
        }

        @Test
        void 跨年周用ISO年而不是日历年() {
            // **最容易错的一处。** 2025-12-29 属于 2026 年第 1 周。
            // 用日历年会算出 "202501" —— 一个不存在的索引，
            // 而错索引名返回 0 行、不报错。
            assertEquals("sk_traffic_kfk_pos_week_202601",
                    EsIndexPattern.weekly("sk_traffic_kfk_pos_week")
                            .resolve(LocalDate.of(2025, 12, 29)));
        }

        @Test
        void 带分隔符的日期() {
            assertEquals("sk_menber_account_info_2026_09_01",
                    new EsIndexPattern(EsIndexPattern.Kind.DATED,
                            "sk_menber_account_info_{date}", "yyyy_MM_dd")
                            .resolve(LocalDate.of(2026, 9, 1)));
        }

        @Test
        void 点分隔的日期() {
            assertEquals("filebeat-6.8.6-2026.09.02",
                    new EsIndexPattern(EsIndexPattern.Kind.DATED,
                            "filebeat-6.8.6-{date}", "yyyy.MM.dd")
                            .resolve(LocalDate.of(2026, 9, 2)));
        }
    }

    @Nested
    @DisplayName("通配符建议（不是推断）")
    class Suggest {

        @Test
        void 剥掉末尾日期段() {
            assertEquals("sk_traffic_pos_day_*",
                    EsIndexPattern.suggestWildcard("sk_traffic_pos_day_20250801"));
            assertEquals("sk_traffic_kfk_pos_week_*",
                    EsIndexPattern.suggestWildcard("sk_traffic_kfk_pos_week_202520"));
            assertEquals("sk_menber_account_info_*",
                    EsIndexPattern.suggestWildcard("sk_menber_account_info_2026_09_01"));
        }

        @Test
        void 名字里本身带数字时会剥过头() {
            // **这就是为什么它只是"建议"。**
            //
            // filebeat-6.8.6-2026.09.02 里的 6.8.6 也是"数字+分隔符"的形状，
            // 于是剥到最后得到 filebeat-* —— 会误匹配 filebeat-* 的其它系列。
            //
            // 这个缺陷不修：修它需要知道"哪一段是日期"，而那正是不可靠的推理。
            // 界面上让人看到建议并改写，比代码猜准更可靠。
            assertEquals("filebeat-*",
                    EsIndexPattern.suggestWildcard("filebeat-6.8.6-2026.09.02"));

            // 对比：前缀里没有数字的索引名，建议是准确的
            assertEquals("sk_traffic_pos_day_*",
                    EsIndexPattern.suggestWildcard("sk_traffic_pos_day_20250801"));
        }

        @Test
        void 没有日期段的索引名原样加星() {
            assertEquals("api_*", EsIndexPattern.suggestWildcard("api"));
        }

        @Test
        void 空输入返回空串而不是抛异常() {
            assertEquals("", EsIndexPattern.suggestWildcard(null));
            assertEquals("", EsIndexPattern.suggestWildcard(""));
        }
    }

    @Nested
    @DisplayName("输入契约")
    class Contract {

        @Test
        void 通配符模式必须有星号() {
            assertThrows(IllegalArgumentException.class,
                    () -> new EsIndexPattern(EsIndexPattern.Kind.WILDCARD,
                            "sk_traffic_pos_day", null));
        }

        @Test
        void 展开模式必须有占位符与格式() {
            assertThrows(IllegalArgumentException.class,
                    () -> new EsIndexPattern(EsIndexPattern.Kind.DATED,
                            "sk_traffic_pos_day", "yyyyMMdd"));
            // 有占位符但没格式：留空的后果是安静地查错索引
            assertThrows(IllegalArgumentException.class,
                    () -> new EsIndexPattern(EsIndexPattern.Kind.DATED,
                            "sk_{date}", null));
        }

        @Test
        void 未知类型拒绝() {
            assertThrows(IllegalArgumentException.class,
                    () -> EsIndexPattern.Kind.of("WHATEVER"));
        }
    }
}
