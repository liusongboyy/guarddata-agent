package com.liusongboyy.guarddata.service.attribution;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code gd_attribution} 的读写，以及归因取数所需的查询。
 */
@Mapper
public interface AttributionMapper {

    /**
     * 写入归因结果。**幂等：同一异常重复归因覆盖而不是追加。**
     *
     * <p>归因是"给定这些事实算出结论"——重跑得到同一个结论，
     * 追加记录只会让"归因了几次"变成噪音，而且详情页会显示重复的结论。
     * 与 {@code gd_metric_point} 的 {@code (check_id, ts)} 同一个判据。
     */
    @Insert("""
            INSERT INTO gd_attribution
                (incident_id, anomaly_id, status, stop_reason, findings_json,
                 hypotheses_json, plan_json, model_key, duration_ms, created_at)
            VALUES
                (#{incidentId}, #{anomalyId}, #{status}, #{stopReason}, #{findingsJson},
                 #{hypothesesJson}, #{planJson}, #{modelKey}, #{durationMs}, NOW())
            ON DUPLICATE KEY UPDATE
                incident_id = VALUES(incident_id),
                status = VALUES(status),
                stop_reason = VALUES(stop_reason),
                findings_json = VALUES(findings_json),
                hypotheses_json = VALUES(hypotheses_json),
                plan_json = VALUES(plan_json),
                model_key = VALUES(model_key),
                duration_ms = VALUES(duration_ms),
                created_at = VALUES(created_at)
            """)
    int insert(Map<String, Object> params);

    @Select("""
            SELECT id, incident_id AS incidentId, anomaly_id AS anomalyId, status,
                   stop_reason AS stopReason, findings_json AS findingsJson,
                   hypotheses_json AS hypothesesJson, plan_json AS planJson,
                   model_key AS modelKey, duration_ms AS durationMs
            FROM gd_attribution
            WHERE incident_id = #{incidentId}
            ORDER BY id DESC
            LIMIT 1
            """)
    AttributionRow selectByIncident(@Param("incidentId") long incidentId);

    /**
     * 同期同表的其它异常，供 L1 对照。
     *
     * <p>取的是**同一业务时间窗**（±1 天）：L1 判的是"行数是不是也掉了"，
     * 而比较的对象必须是同一个数据时间。用检测时间会混进补跑的历史异常。
     */
    @Select("""
            SELECT a.kind, a.deviation, a.check_id AS checkId
            FROM gd_anomaly a
            WHERE a.table_id = #{tableId}
              AND a.id <> #{excludeAnomalyId}
              AND a.ts >= #{from}
              AND a.ts < #{to}
            """)
    List<Map<String, Object>> selectPeerAnomalies(@Param("tableId") long tableId,
                                                 @Param("excludeAnomalyId") long excludeAnomalyId,
                                                 @Param("from") LocalDateTime from,
                                                 @Param("to") LocalDateTime to);

    /** 一张表的维度候选（ADR-0005 的 `dimension_selected`）。 */
    @Select("""
            SELECT column_name AS columnName, distinct_count AS cardinality
            FROM gd_table_column
            WHERE table_id = #{tableId}
              AND dimension_selected = 1
              AND distinct_count IS NOT NULL
              AND distinct_count BETWEEN 2 AND 50
            ORDER BY dimension_rank
            """)
    List<Map<String, Object>> selectDimensions(@Param("tableId") long tableId);

    /** 归因结果的读模型。 */
    record AttributionRow(long id, long incidentId, long anomalyId, String status,
                          String stopReason, String findingsJson, String hypothesesJson,
                          String planJson, String modelKey, long durationMs) {
    }
}
