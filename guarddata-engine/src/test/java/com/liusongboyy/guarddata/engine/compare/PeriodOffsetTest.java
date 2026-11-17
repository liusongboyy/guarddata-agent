package com.liusongboyy.guarddata.engine.compare;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.liusongboyy.guarddata.engine.detect.DetectionSpec;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 自定义参照偏移。
 *
 * <h2>为什么要能自定义</h2>
 *
 * <p>「环比 1 天」「同比 7 天」只是两个最常见的默认值。真实的对比需求还有：
 * 与 2 天前比（避开周末的周一综合征）、与 30 天前比（月趋势）、
 * 与 364 天前比（去年同周、对齐星期几）。硬编码会让这些场景无法表达。
 */
@DisplayName("自定义参照偏移")
class PeriodOffsetTest {

    @Test
    void 预设值保持不变() {
        assertEquals(1, PeriodCompare.MOM.defaultOffsetDays());
        assertEquals(7, PeriodCompare.YOY.defaultOffsetDays());
    }

    @Test
    void 自定义偏移覆盖预设() {
        DetectionSpecHolder h = new DetectionSpecHolder();
        assertEquals(1, h.mom.effectivePeriodOffsetDays(), "未配自定义时用预设");
        assertEquals(2, h.mom2.effectivePeriodOffsetDays(), "配了就用自定义");
        assertEquals(364, h.yoy364.effectivePeriodOffsetDays());
    }

    @Test
    void 偏移必须在合法范围内() {
        assertThrows(IllegalArgumentException.class, () -> PeriodCompare.validateOffset(0));
        assertThrows(IllegalArgumentException.class, () -> PeriodCompare.validateOffset(-1));
        assertThrows(IllegalArgumentException.class, () -> PeriodCompare.validateOffset(3651));
        // 边界合法
        assertDoesNotThrow(() -> PeriodCompare.validateOffset(1));
        assertDoesNotThrow(() -> PeriodCompare.validateOffset(3650));
    }

    @Test
    void 超范围的偏移在构造配置时就被拒绝() {
        // 配了 4000 天：数据保留期之外，查也为空，只会让检查每天 ERROR。
        // 与其让它跑，不如保存时就拒绝
        assertThrows(IllegalArgumentException.class,
                () -> DetectionSpec.defaults().withPeriodCompare(PeriodCompare.MOM, 0.3, 4000));
    }

    @Test
    void 没有配置比较方式时偏移无意义() {
        assertEquals(0, DetectionSpec.defaults().effectivePeriodOffsetDays());
    }

    /** 测试夹具：避免每个断言都写一遍完整的 DetectionSpec。 */
    private static final class DetectionSpecHolder {
        final com.liusongboyy.guarddata.engine.detect.DetectionSpec mom =
                com.liusongboyy.guarddata.engine.detect.DetectionSpec.defaults()
                        .withPeriodCompare(PeriodCompare.MOM, 0.3);
        final com.liusongboyy.guarddata.engine.detect.DetectionSpec mom2 =
                com.liusongboyy.guarddata.engine.detect.DetectionSpec.defaults()
                        .withPeriodCompare(PeriodCompare.MOM, 0.3, 2);
        final com.liusongboyy.guarddata.engine.detect.DetectionSpec yoy364 =
                com.liusongboyy.guarddata.engine.detect.DetectionSpec.defaults()
                        .withPeriodCompare(PeriodCompare.YOY, 0.3, 364);
    }
}
