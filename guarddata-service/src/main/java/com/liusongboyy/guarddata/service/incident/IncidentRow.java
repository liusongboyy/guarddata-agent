package com.liusongboyy.guarddata.service.incident;

import java.time.LocalDateTime;

/**
 * 事件列表/详情的一行：{@code gd_incident} + 关联表的展示名。
 *
 * <h2>为什么带 {@code tableName}</h2>
 *
 * <p>事件的处置起点是「哪张表」。只给 {@code tableId} 的话，界面上只能显示
 * 「表 #2」——而人在排查时看的是业务表名。让前端再发一次请求去查表名，
 * 等于把一次列表渲染变成 N+1 次往返。
 *
 * <p>{@code label} 为空时回落成物理表名（见 Mapper 里的 {@code COALESCE}）：
 * 接入时没填显示名的表很常见，不该因此显示空白。
 */
public record IncidentRow(
        long id,
        long tableId,
        /** 展示名：优先 {@code gd_table.label}，否则物理表名。表已被删除时为 null */
        String tableName,
        String severity,
        String status,
        LocalDateTime fromTs,
        LocalDateTime toTs,
        int anomalyCount,
        String title,
        String ignoreReason,
        LocalDateTime lastPushedAt,
        LocalDateTime acknowledgedAt,
        LocalDateTime resolvedAt
) {
}
