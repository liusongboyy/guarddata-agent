package com.liusongboyy.guarddata.engine.incident;

import java.time.LocalDateTime;

/**
 * 一条异常：一次判定结果为 WARN / FAIL / ERROR 时的记录。
 *
 * <h2>为什么 ERROR 也在这里</h2>
 *
 * <p>「监控失效」是需要人处理的事，而且比数据异常更紧急——
 * 数据异常时至少还能看，监控失效意味着所有其它检查的结果都可能已经不可靠。
 * 但它与数据异常**措辞完全不同**（需求 A6）：前者是"连不上库"，
 * 不能说成"数据看起来不对"。
 *
 * <h2>为什么不带 SQL 与基线明细</h2>
 *
 * <p>它们已经在 {@code gd_check_run} 里，{@code anomaly_id} 指回去即可。
 * 复制一份会让两份数据在补跑后不一致。
 *
 * @param id        异常 id
 * @param tableId   所属表。**合并的唯一依据**
 * @param checkId   所属检查
 * @param checkName 检查名，告警卡片要用
 * @param severity  严重度
 * @param at        异常发生的时间（业务时间）
 */
public record Anomaly(
        long id,
        long tableId,
        long checkId,
        String checkName,
        AnomalySeverity severity,
        LocalDateTime at,
        // 下面的字段为卡片展示所需，合并逻辑不看它们
        AnomalyKind kind,
        boolean monitoringFailure
) {

    public Anomaly {
        if (checkName == null) {
            checkName = "";
        }
        if (kind == null) {
            kind = AnomalyKind.METRIC_DEVIATION;
        }
    }

    /** 兼容构造：kind 与 monitoringFailure 取默认值。 */
    public Anomaly(long id, long tableId, long checkId, String checkName,
                   AnomalySeverity severity, LocalDateTime at) {
        this(id, tableId, checkId, checkName, severity, at, AnomalyKind.METRIC_DEVIATION, false);
    }

    /** 是不是"监控失效"型异常。决定卡片措辞。 */
    public boolean isMonitoringFailure() {
        return monitoringFailure;
    }
}
