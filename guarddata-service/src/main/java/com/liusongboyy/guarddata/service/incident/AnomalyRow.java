package com.liusongboyy.guarddata.service.incident;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * {@code gd_anomaly} 的一行。
 *
 * <p>值字段用 {@code BigDecimal} 而不是 {@code double}：
 * 当前值与基线中心会直接显示在卡片上，"12.3 万"与"12.300000001 万"
 * 在用户眼里的区别是"系统算错了"。
 */
public record AnomalyRow(
        long id,
        long checkId,
        long tableId,
        long runId,
        LocalDateTime ts,
        LocalDateTime detectedAt,
        String severity,
        String kind,
        boolean monitoringFailure,
        BigDecimal currentValue,
        BigDecimal baselineCenter,
        Double deviation,
        Double score,
        String scoreKind,
        String confidence,
        Long incidentId
) {
}
