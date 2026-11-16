package com.liusongboyy.guarddata.engine.incident;

import java.util.Locale;

/**
 * 事件状态（需求 F4.5）。
 *
 * <pre>
 * OPEN ──ack──► ACKNOWLEDGED ──resolve──► RESOLVED
 *   │                  │
 *   ├──resolve─────────┘
 *   │
 *   └──ignore(原因)──► IGNORED
 * </pre>
 */
public enum IncidentStatus {

    /** 新事件，没人处理。 */
    OPEN,
    /** 有人接了，在处理中。 */
    ACKNOWLEDGED,
    /** 已解决。终态。 */
    RESOLVED,
    /** 已忽略（必须填原因）。终态。 */
    IGNORED;

    public boolean isTerminal() {
        return this == RESOLVED || this == IGNORED;
    }

    /**
     * 是否活跃。**只有 OPEN 算活跃**——参与同表时间窗合并的只有它。
     *
     * <p>{@code ACKNOWLEDGED} 不算：有人已经在处理了，此时来的新异常
     * 应该开新事件或显式并入，而不是悄悄混进一个"已经在看"的事件里——
     * 那会让人以为自己看到的是最初那个问题。
     */
    public boolean isActive() {
        return this == OPEN;
    }

    public static IncidentStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("事件状态不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知事件状态：" + raw);
        }
    }
}
