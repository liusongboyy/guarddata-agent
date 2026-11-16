package com.liusongboyy.guarddata.service.incident;

import java.time.LocalDateTime;

/**
 * {@code gd_incident} 的一行。
 */
public record IncidentRow(
        long id,
        long tableId,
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
