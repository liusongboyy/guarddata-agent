package com.liusongboyy.guarddata.engine.incident;

/**
 * 事件状态转换（需求 F4.5）。**纯函数。**
 *
 * <h2>为什么忽略必须填原因</h2>
 *
 * <p>「忽略」是唯一一个**不解决问题也不留待办**的出口。不填原因的话，
 * 三个月后没人知道当初为什么忽略——而误报率是一级指标（GLOSSARY），
 * 没有原因就无法判断这条忽略是"确实是误报"还是"当时懒得看"。
 *
 * <h2>为什么终态不可再转换</h2>
 *
 * <p>同一个问题复发应该开**新事件**：把旧事件重新打开会让
 * "这次持续了多久"变成一个跨越两次故障的假数字。
 * （P1 的显式 reopen 是另一件事，需要带原因，M2 不做。）
 */
public final class IncidentStateMachine {

    private IncidentStateMachine() {
    }

    /** 人可以对事件做的动作。 */
    public enum Action {
        /** 认领："我在看了"。 */
        ACKNOWLEDGE,
        /** 解决："问题没了"。 */
        RESOLVE,
        /** 忽略："这不是问题"。**必须带原因。** */
        IGNORE
    }

    /**
     * 计算下一个状态。
     *
     * @param current 当前状态
     * @param action  动作
     * @param reason  忽略原因。{@link Action#IGNORE} 时必填，其余动作忽略此参数
     * @return 下一个状态
     * @throws IllegalStateException 转换不合法，或 IGNORE 没给原因
     */
    public static IncidentStatus transition(IncidentStatus current, Action action, String reason) {
        if (current == null) {
            throw new IllegalArgumentException("当前状态不能为空");
        }
        if (action == null) {
            throw new IllegalArgumentException("动作不能为空");
        }
        if (current.isTerminal()) {
            throw new IllegalStateException(
                    "事件已是终态 %s，不能执行 %s".formatted(current, action));
        }

        return switch (action) {
            case ACKNOWLEDGE -> {
                if (current != IncidentStatus.OPEN) {
                    throw new IllegalStateException(
                            "事件当前是 %s，不能执行 %s".formatted(current, action));
                }
                yield IncidentStatus.ACKNOWLEDGED;
            }
            case RESOLVE -> {
                // OPEN 与 ACKNOWLEDGED 都能直接解决：
                // 有时候人一眼就修好了，没工夫先点"我知道"
                if (current != IncidentStatus.OPEN
                        && current != IncidentStatus.ACKNOWLEDGED) {
                    throw new IllegalStateException(
                            "事件当前是 %s，不能执行 %s".formatted(current, action));
                }
                yield IncidentStatus.RESOLVED;
            }
            case IGNORE -> {
                if (reason == null || reason.isBlank()) {
                    throw new IllegalStateException(
                            "忽略事件必须填写原因——否则三个月后没人知道当初为什么忽略，"
                                    + "误报率也就无从统计");
                }
                yield IncidentStatus.IGNORED;
            }
        };
    }
}
