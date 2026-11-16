package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 配置的输入契约。
 *
 * <p>这个类锁住的是一条原则：**配错了要在构造期炸，不要在算的时候静默偏移**。
 * 每个断言背后都对应一个"报错了但看不出原因"的失败形态。
 */
@DisplayName("基线配置")
class BaselineSpecTest {

    @Test
    void 默认值就是文档里写的那些数字() {
        BaselineSpec d = BaselineSpec.defaults();
        assertEquals(0.005, d.minRelativeTolerance(), 1e-12, "需求 §5.2 的最小容差 0.5%");
        assertEquals(1.0, d.absoluteFloor(), 1e-12, "中心值为 0 时的兜底");
        assertEquals(8, d.minHistoryForMad(), "feasibility §2.3 的降级阶梯");
        assertEquals(4, d.minBucketSize(), "28 点分 7 桶平均每桶 4 点");
        assertEquals(BaselineMode.AUTO, d.mode());
        assertEquals(Seasonality.DAILY, d.seasonality());
    }

    @Test
    void 绝对下限不能为零() {
        // 为零时「中心 0 + MAD 0」仍然除零，兜底等于没做
        assertThrows(IllegalArgumentException.class,
                () -> new BaselineSpec(BaselineMode.AUTO, 0.005, 0, Seasonality.NONE, 8, 4, null));
    }

    @Test
    void MAD至少需要两个点() {
        // 1 个点的 MAD 恒为 0，兜底容差会变成唯一判据——那不是基线
        assertThrows(IllegalArgumentException.class,
                () -> new BaselineSpec(BaselineMode.AUTO, 0.005, 1.0, Seasonality.NONE, 1, 4, null));
    }

    @Test
    void 当期采样比例必须落在零到一之间() {
        assertThrows(IllegalArgumentException.class,
                () -> BaselineSpec.defaults().withSampleRatio(0.0));
        assertThrows(IllegalArgumentException.class,
                () -> BaselineSpec.defaults().withSampleRatio(1.0));
        // null 表示全量当期，合法
        assertNull(BaselineSpec.defaults().withSampleRatio(null).currentSampleRatio());
    }

    @Test
    void 未知模式拒绝而不回落AUTO() {
        // 回落会让配置写错的检查静默按"自动"运行，而人以为配的是固定阈值
        assertThrows(IllegalArgumentException.class, () -> BaselineMode.parse("WHATEVER"));
        assertEquals(BaselineMode.AUTO, BaselineMode.parse(null));
        assertEquals(BaselineMode.AUTO, BaselineMode.parse("  "));
        assertEquals(BaselineMode.SEASONAL_MAD, BaselineMode.parse("seasonal_mad"));
    }
}
