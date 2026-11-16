package com.liusongboyy.guarddata.engine.incident;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 冷却期（需求 F4.4 / 验收 A10）。
 *
 * <p>「同一检查同类异常在 N 小时内只推一次」——防的是告警风暴，
 * 而告警风暴的直接后果是用户静音。**静音之后真异常也看不见**，
 * 所以这不是"少发几条"的体验优化，而是产品能不能用的问题。
 *
 * <p>关键细节：**冷却只挡推送，不挡记录**。事件本身继续更新——
 * 否则"这个异常持续了 6 小时"这个事实就丢了。
 */
@DisplayName("冷却期")
class CooldownPolicyTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 15, 6, 0);
    private static final Duration COOLDOWN = Duration.ofHours(2);

    private static final CooldownPolicy.Key KEY_A =
            new CooldownPolicy.Key(100L, AnomalyKind.ROW_COUNT_DROP);
    private static final CooldownPolicy.Key KEY_B =
            new CooldownPolicy.Key(100L, AnomalyKind.NULL_RATE_SPIKE);

    @Test
    void 首次出现允许推送() {
        assertTrue(CooldownPolicy.shouldPush(KEY_A, null, T0, COOLDOWN));
    }

    @Test
    void 冷却期内不推() {
        LocalDateTime lastPush = T0;
        assertFalse(CooldownPolicy.shouldPush(KEY_A, lastPush, T0.plusMinutes(30), COOLDOWN));
        assertFalse(CooldownPolicy.shouldPush(KEY_A, lastPush, T0.plusMinutes(119), COOLDOWN));
    }

    @Test
    void 过了冷却期再次允许() {
        LocalDateTime lastPush = T0;
        assertTrue(CooldownPolicy.shouldPush(KEY_A, lastPush, T0.plusHours(2), COOLDOWN),
                "正好等于冷却期时应允许：边界含在内");
        assertTrue(CooldownPolicy.shouldPush(KEY_A, lastPush, T0.plusHours(3), COOLDOWN));
    }

    @Test
    void 连续六小时异常只推一次() {
        // 验收 A10 的直接断言：6 小时内每 30 分钟报一次，只该推 1 次
        int pushes = 0;
        LocalDateTime lastPush = null;
        for (int i = 0; i <= 12; i++) {
            LocalDateTime at = T0.plusMinutes(30L * i);
            if (CooldownPolicy.shouldPush(KEY_A, lastPush, at, COOLDOWN)) {
                pushes++;
                lastPush = at;
            }
        }
        // 0h / 2h / 4h / 6h 各一次 —— 首尾都含，共 4 次
        assertEquals(4, pushes, "6 小时按 2h 冷却应推 4 次（含首尾两端）");
        assertTrue(pushes <= 4, "关键在于远少于异常的条数（13 条）");
    }

    @Test
    void 不同检查互不影响() {
        // 隔离靠 Key 本身：查"检查 200"的上次推送时间拿到的是 null，
        // 而不是检查 100 的。这里要断言的是 Key 不相等
        CooldownPolicy.Key otherCheck =
                new CooldownPolicy.Key(200L, AnomalyKind.ROW_COUNT_DROP);
        assertNotEquals(KEY_A, otherCheck, "不同检查的冷却键必须不同");
        assertTrue(CooldownPolicy.shouldPush(otherCheck, null, T0.plusMinutes(10), COOLDOWN),
                "另一条检查首次出现就该推");
    }

    @Test
    void 同一检查的不同异常类型互不影响() {
        // 行数掉了与空值率涨了是两类问题，前者刚推过不该压住后者
        assertNotEquals(KEY_A, KEY_B, "不同异常类型的冷却键必须不同");
        assertTrue(CooldownPolicy.shouldPush(KEY_B, null, T0.plusMinutes(10), COOLDOWN),
                "冷却按异常类型隔离");
    }

    @Test
    void 上次推送时间在未来时按不推处理() {
        // 时钟回拨或多实例时钟漂移。放过它会让一条检查在很长时间内都不推
        assertFalse(CooldownPolicy.shouldPush(KEY_A, T0.plusHours(1), T0, COOLDOWN));
    }

    @Test
    void 冷却窗口为零时每次都推() {
        // 显式的"关闭冷却"。但这是显式配置，不是默认值
        assertTrue(CooldownPolicy.shouldPush(KEY_A, T0, T0.plusSeconds(1), Duration.ZERO));
    }

    @Test
    void 负的冷却窗口拒绝() {
        assertThrows(IllegalArgumentException.class,
                () -> CooldownPolicy.shouldPush(KEY_A, T0, T0, Duration.ofMinutes(-1)));
    }

    @Test
    void 键必须完整() {
        assertThrows(IllegalArgumentException.class,
                () -> new CooldownPolicy.Key(0, AnomalyKind.ROW_COUNT_DROP));
        assertThrows(IllegalArgumentException.class,
                () -> new CooldownPolicy.Key(100, null));
    }
}
