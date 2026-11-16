package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code gd_metric_point} 与 {@code gd_check_run} 的读写。
 *
 * <h2>指标点写入必须幂等</h2>
 *
 * <p>唯一键 {@code (check_id, ts)} 是"补跑覆盖而不是追加"的唯一实现处。
 * 用 {@code INSERT ... ON DUPLICATE KEY UPDATE} 而不是"先查再插"：
 * 后者在并发补跑时有两个请求都查不到、都插入，靠唯一键报错——
 * 而那时已经有一半写进去了。
 */
@Mapper
public interface MetricPointMapper {

    @Select("""
            SELECT value, ts, sampled, sample_ratio AS sampleRatio
            FROM gd_metric_point
            WHERE check_id = #{checkId}
              AND ts < #{before}
            ORDER BY ts
            """)
    List<MetricPointRow> selectHistory(@Param("checkId") long checkId,
                                      @Param("before") LocalDateTime before);

    @Insert("""
            INSERT INTO gd_metric_point
                (check_id, ts, collected_at, value, row_count, sampled, sample_ratio, run_id)
            VALUES
                (#{checkId}, #{ts}, #{collectedAt}, #{value}, #{rowCount}, #{sampled},
                 #{sampleRatio}, #{runId})
            ON DUPLICATE KEY UPDATE
                collected_at = VALUES(collected_at),
                value = VALUES(value),
                row_count = VALUES(row_count),
                sampled = VALUES(sampled),
                sample_ratio = VALUES(sample_ratio),
                run_id = VALUES(run_id)
            """)
    int upsertPoint(Map<String, Object> params);

    @Insert("""
            INSERT INTO gd_check_run
                (check_id, ts, status, started_at, duration_ms, scanned_rows, sampled,
                 sample_ratio, executed_sql, score, score_kind, deviation, triggered_by,
                 confidence, baseline_json, error_message)
            VALUES
                (#{checkId}, #{ts}, #{status}, #{startedAt}, #{durationMs}, #{scannedRows},
                 #{sampled}, #{sampleRatio}, #{executedSql}, #{score}, #{scoreKind},
                 #{deviation}, #{triggeredBy}, #{confidence}, #{baselineJson}, #{errorMessage})
            ON DUPLICATE KEY UPDATE
                status = VALUES(status),
                started_at = VALUES(started_at),
                duration_ms = VALUES(duration_ms),
                scanned_rows = VALUES(scanned_rows),
                sampled = VALUES(sampled),
                sample_ratio = VALUES(sample_ratio),
                executed_sql = VALUES(executed_sql),
                score = VALUES(score),
                score_kind = VALUES(score_kind),
                deviation = VALUES(deviation),
                triggered_by = VALUES(triggered_by),
                confidence = VALUES(confidence),
                baseline_json = VALUES(baseline_json),
                error_message = VALUES(error_message)
            """)
    int upsertRun(Map<String, Object> params);

    @Select("""
            SELECT id FROM gd_check_run WHERE check_id = #{checkId} AND ts = #{ts}
            """)
    Long findRunId(@Param("checkId") long checkId, @Param("ts") LocalDateTime ts);

    /** 指标点读模型。{@code value} 用 BigDecimal 保精度。 */
    record MetricPointRow(BigDecimal value, LocalDateTime ts, boolean sampled,
                          BigDecimal sampleRatio) {
    }
}
