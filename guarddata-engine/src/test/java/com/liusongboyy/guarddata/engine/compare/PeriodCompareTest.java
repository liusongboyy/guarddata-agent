package com.liusongboyy.guarddata.engine.compare;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 环比 / 同比。
 *
 * <h2>它不是一种"基线"，是一种"参照点"</h2>
 *
 * <p>MAD 基线回答"平时在这附近晃多少"，环比回答"和上一期比差了多少"。
 * 两者的失效场景不同：MAD 在序列有强趋势时会把每一步增长都报成异常，
 * 而环比在每周有固定节奏时会把每个周一都报成异常。
 *
 * <p>所以它们是**并存**的判定方式，不是替换关系。本类只算"与参照点差多少"，
 * 至于差多少算异常仍由 {@code DetectionSpec} 的阈值决定。
 */
@DisplayName("环比同比")
class PeriodCompareTest {

    @Test
    void 环比是与上一期比() {
        assertEquals(PeriodCompare.YOY, PeriodCompare.parse("YOY"));
        assertEquals(PeriodCompare.MOM, PeriodCompare.parse("MOM"));
    }

    @Test
    void 变化率是相对上一期的百分比() {
        // 100 → 62：变化 -38%
        assertEquals(-0.38, PeriodCompare.relativeChange(62, 100), 1e-9);
        assertEquals(0.5, PeriodCompare.relativeChange(150, 100), 1e-9);
    }

    @Test
    void 上一期为零时变化率无定义() {
        // 0 → 100 的"变化率"是无穷大，不是 100%。报 Infinity 会让排序与
        // 阈值比较全部失控，所以显式返回 NaN 并让调用方按"无定义"处理
        assertTrue(Double.isNaN(PeriodCompare.relativeChange(100, 0)));
        assertTrue(Double.isNaN(PeriodCompare.relativeChange(0, 0)));
    }

    @Test
    void 两者都为零时不算异常() {
        // 一直没数据不是"变化了"，是"没有东西可变"
        assertFalse(PeriodCompare.isDeviated(0, 0, 0.3));
    }

    @Test
    void 阈值按绝对值判断方向不敏感() {
        // 跌 40% 与涨 40% 在"变化超过 30%"这条规则下同样触发
        assertTrue(PeriodCompare.isDeviated(60, 100, 0.3));
        assertTrue(PeriodCompare.isDeviated(140, 100, 0.3));
        assertFalse(PeriodCompare.isDeviated(80, 100, 0.3));
        // 边界：正好等于阈值算触发（先用排除法确认）
        assertTrue(PeriodCompare.isDeviated(70, 100, 0.3));
    }

    @Test
    void 方向由调用方另行判断() {
        // "只关心下跌"这类约束不在本类里——它是判定配置（Direction）的职责。
        // 本类只给带符号的变化率，方向判断留在 VerdictEvaluator 一处
        assertEquals(-0.4, PeriodCompare.relativeChange(60, 100), 1e-9);
    }
}
