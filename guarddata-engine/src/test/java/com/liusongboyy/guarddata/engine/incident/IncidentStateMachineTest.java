package com.liusongboyy.guarddata.engine.incident;

import com.liusongboyy.guarddata.engine.incident.IncidentStateMachine.Action;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 事件状态机（需求 F4.5）。
 *
 * <p>{@code OPEN → ACKNOWLEDGED → RESOLVED}，外加 {@code IGNORED}。
 *
 * <h2>为什么忽略必须填原因</h2>
 *
 * <p>「忽略」是唯一一个**不解决问题也不留待办**的出口。不填原因的话，
 * 三个月后没人知道当初为什么忽略——而误报率是一级指标（GLOSSARY），
 * 没有原因就无法判断这条忽略是"确实是误报"还是"当时懒得看"。
 *
 * <h2>为什么 RESOLVED 不能再回到 OPEN</h2>
 *
 * <p>同一个问题复发应该开新事件：把旧事件重新打开会让"这次持续了多久"
 * 变成一个跨越两次故障的假数字。而 P1 的"同一事件重开"是另一件事，
 * 需要显式的 reopen 语义（带原因），M2 不做。
 */
@DisplayName("事件状态机")
class IncidentStateMachineTest {

    @Test
    void 正常流转() {
        assertEquals(IncidentStatus.ACKNOWLEDGED,
                IncidentStateMachine.transition(IncidentStatus.OPEN, Action.ACKNOWLEDGE, null));
        assertEquals(IncidentStatus.RESOLVED,
                IncidentStateMachine.transition(IncidentStatus.ACKNOWLEDGED,
                        Action.RESOLVE, null));
        assertEquals(IncidentStatus.RESOLVED,
                IncidentStateMachine.transition(IncidentStatus.OPEN, Action.RESOLVE, null),
                "没确认也能直接解决：有时候人一眼就修好了");
    }

    @Test
    void 忽略必须带原因() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.OPEN, Action.IGNORE, null));
        assertTrue(e.getMessage().contains("原因"), e.getMessage());

        assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.OPEN, Action.IGNORE, "   "));

        assertEquals(IncidentStatus.IGNORED,
                IncidentStateMachine.transition(IncidentStatus.OPEN, Action.IGNORE, "计划内迁移"));
    }

    @Test
    void 已解决的事件不能再次转换() {
        assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.RESOLVED,
                        Action.ACKNOWLEDGE, null));
        assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.RESOLVED,
                        Action.RESOLVE, null));
    }

    @Test
    void 已忽略的事件不能确认也不能解决() {
        assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.IGNORED,
                        Action.ACKNOWLEDGE, null));
        assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.IGNORED,
                        Action.RESOLVE, null));
    }

    @Test
    void 确认后仍可忽略() {
        // 人确认了"这是真的"，随后发现是已知迁移 —— 允许
        assertEquals(IncidentStatus.IGNORED,
                IncidentStateMachine.transition(IncidentStatus.ACKNOWLEDGED,
                        Action.IGNORE, "上游已知问题"));
    }

    @Test
    void 非法转换的报错要给出当前状态与动作() {
        // 前端拿这个 message 显示，得让人知道为什么点不动
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> IncidentStateMachine.transition(IncidentStatus.RESOLVED,
                        Action.ACKNOWLEDGE, null));
        assertTrue(e.getMessage().contains("RESOLVED"), e.getMessage());
        assertTrue(e.getMessage().contains("ACKNOWLEDGE"), e.getMessage());
    }

    @Test
    void 终态判定() {
        assertTrue(IncidentStatus.RESOLVED.isTerminal());
        assertTrue(IncidentStatus.IGNORED.isTerminal());
        assertFalse(IncidentStatus.OPEN.isTerminal());
        assertFalse(IncidentStatus.ACKNOWLEDGED.isTerminal());
    }

    @Test
    void 只有OPEN算活跃() {
        // 活跃事件才参与"同表 + 时间窗"合并。已解决的旧事件不该被新异常污染
        assertTrue(IncidentStatus.OPEN.isActive());
        assertFalse(IncidentStatus.ACKNOWLEDGED.isActive(),
                "已确认的事件算在处理中，新异常应开新事件或明确并入");
        assertFalse(IncidentStatus.RESOLVED.isActive());
        assertFalse(IncidentStatus.IGNORED.isActive());
    }
}
