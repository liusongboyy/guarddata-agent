package com.liusongboyy.guarddata.service.incident;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 异常与事件的读写。
 *
 * <h2>合并与冷却的查询都在这里，而不是散在 Service 里拼 SQL</h2>
 *
 * <p>它们决定了"一个事件是什么"，是业务规则的一部分。放在 Mapper 上
 * 让规则只有一处可查——散在 Service 里的 {@code if} 会因为新增条件
 * 而慢慢长成两套不一致的判断。
 */
@Mapper
public interface IncidentMapper {

    // ── 异常 ──

    /**
     * 尚未合并进任何事件的异常，按时间升序。
     *
     * <p>合并任务只处理这些：已经挂到事件上的不该被重新分组——
     * 那会把一个已确认的事件拆散。
     *
     * @param since 只看这之后发现的。补跑历史分区时会产生很久以前的异常，
     *              它们不该在下一个 tick 里被当成新告警推出去
     */
    @Select("""
            SELECT id, check_id AS checkId, table_id AS tableId, run_id AS runId,
                   ts, detected_at AS detectedAt, severity, kind,
                   monitoring_failure AS monitoringFailure,
                   current_value AS currentValue, baseline_center AS baselineCenter,
                   deviation, score, score_kind AS scoreKind, confidence,
                   incident_id AS incidentId
            FROM gd_anomaly
            WHERE incident_id IS NULL
              AND detected_at >= #{since}
            ORDER BY ts, id
            """)
    List<AnomalyRow> selectPending(@Param("since") LocalDateTime since);

    @Insert("""
            INSERT INTO gd_anomaly
                (check_id, table_id, run_id, ts, detected_at, severity, kind,
                 monitoring_failure, current_value, baseline_center, deviation, score,
                 score_kind, confidence)
            VALUES
                (#{checkId}, #{tableId}, #{runId}, #{ts}, #{detectedAt}, #{severity}, #{kind},
                 #{monitoringFailure}, #{currentValue}, #{baselineCenter}, #{deviation},
                 #{score}, #{scoreKind}, #{confidence})
            -- **幂等。** 唯一键是 (check_id, ts, kind)。
            --
            -- 重跑检查（补跑历史分区、手工点「立即执行」）会重复判定同一个
            -- 业务时间。没有这条时每次重跑都追加一行，库里堆出多条一模一样的
            -- 异常，而事件里的「异常数」跟着虚高——实测连跑三次留下四条。
            --
            -- 重跑覆盖 run_id 与各项读数（它们是"这次算出来的"），
            -- **不动 incident_id**：已经合并进事件的事实不该因为重跑而丢失，
            -- 那会让事件的异常明细凭空变少。
            ON DUPLICATE KEY UPDATE
                run_id = VALUES(run_id),
                detected_at = VALUES(detected_at),
                severity = VALUES(severity),
                monitoring_failure = VALUES(monitoring_failure),
                current_value = VALUES(current_value),
                baseline_center = VALUES(baseline_center),
                deviation = VALUES(deviation),
                score = VALUES(score),
                score_kind = VALUES(score_kind),
                confidence = VALUES(confidence)
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertAnomaly(Map<String, Object> params);

    @Update("UPDATE gd_anomaly SET incident_id = #{incidentId} WHERE id = #{anomalyId}")
    int linkAnomaly(@Param("anomalyId") long anomalyId, @Param("incidentId") long incidentId);

    @Select("""
            SELECT id, check_id AS checkId, table_id AS tableId, run_id AS runId,
                   ts, detected_at AS detectedAt, severity, kind,
                   monitoring_failure AS monitoringFailure,
                   current_value AS currentValue, baseline_center AS baselineCenter,
                   deviation, score, score_kind AS scoreKind, confidence,
                   incident_id AS incidentId
            FROM gd_anomaly
            WHERE incident_id = #{incidentId}
            ORDER BY ts, id
            """)
    List<AnomalyRow> selectByIncident(@Param("incidentId") long incidentId);

    /**
     * 某个检查最近一次产生同类异常的时间。
     *
     * <p>冷却判定的数据来源：**取异常而不是取"上次推送"**，因为
     * 推送失败（飞书挂了）时异常仍然存在，而那正是最该在恢复后补推的情况。
     */
    @Select("""
            SELECT MAX(detected_at) FROM gd_anomaly
            WHERE check_id = #{checkId} AND kind = #{kind} AND id <> #{excludeId}
            """)
    LocalDateTime lastAnomalyAt(@Param("checkId") long checkId,
                                @Param("kind") String kind,
                                @Param("excludeId") long excludeId);

    // ── 事件 ──

    @Insert("""
            INSERT INTO gd_incident
                (table_id, severity, status, from_ts, to_ts, anomaly_count, title)
            VALUES
                (#{tableId}, #{severity}, 'OPEN', #{fromTs}, #{toTs}, #{anomalyCount}, #{title})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertIncident(Map<String, Object> params);

    @Select("""
            SELECT i.id, i.table_id AS tableId,
                   COALESCE(t.label, t.table_name) AS tableName,
                   i.severity, i.status, i.from_ts AS fromTs, i.to_ts AS toTs,
                   i.anomaly_count AS anomalyCount, i.title, i.ignore_reason AS ignoreReason,
                   i.last_pushed_at AS lastPushedAt, i.acknowledged_at AS acknowledgedAt,
                   i.resolved_at AS resolvedAt
            FROM gd_incident i
            -- LEFT 而不是 INNER：表被移除接入后，历史事件仍要能看。
            -- 用 INNER 会让那些事件从列表里消失，看起来像"事件没了"
            LEFT JOIN gd_table t ON t.id = i.table_id
            WHERE i.id = #{id}
            """)
    IncidentRow selectIncident(@Param("id") long id);

    /**
     * 找可并入的 OPEN 事件。
     *
     * <p>条件：同表、状态 OPEN、且**时间窗相邻**（新异常时间 &lt;= to_ts + 窗口）。
     * 只认 OPEN：{@code ACKNOWLEDGED} 的事件已经有人在处理，
     * 悄悄往里塞新异常会让人以为自己看到的是最初那个问题。
     */
    @Select("""
            SELECT i.id, i.table_id AS tableId,
                   COALESCE(t.label, t.table_name) AS tableName,
                   i.severity, i.status, i.from_ts AS fromTs, i.to_ts AS toTs,
                   i.anomaly_count AS anomalyCount, i.title, i.ignore_reason AS ignoreReason,
                   i.last_pushed_at AS lastPushedAt, i.acknowledged_at AS acknowledgedAt,
                   i.resolved_at AS resolvedAt
            FROM gd_incident i
            LEFT JOIN gd_table t ON t.id = i.table_id
            WHERE i.table_id = #{tableId}
              AND i.status = 'OPEN'
              AND i.to_ts >= #{fromTs}
              AND i.from_ts <= #{toTs}
            ORDER BY i.to_ts DESC
            LIMIT 1
            """)
    IncidentRow findMergeableIncident(@Param("tableId") long tableId,
                                     @Param("fromTs") LocalDateTime fromTs,
                                     @Param("toTs") LocalDateTime toTs);

    /**
     * 事件合并更新。
     *
     * <p>{@code anomaly_count} 用加法而不是覆盖：合并是并集，
     * 覆盖会让"累计有几个指标异常"这个数字在每次合并后变小。
     */
    @Update("""
            UPDATE gd_incident
            SET to_ts = GREATEST(to_ts, #{toTs}),
                from_ts = LEAST(from_ts, #{fromTs}),
                anomaly_count = anomaly_count + #{added},
                severity = #{severity}
            WHERE id = #{id}
            """)
    int mergeIntoIncident(Map<String, Object> params);

    @Update("UPDATE gd_incident SET last_pushed_at = #{at} WHERE id = #{id}")
    int markPushed(@Param("id") long id, @Param("at") LocalDateTime at);

    @Update("""
            UPDATE gd_incident
            SET status = #{status},
                ignore_reason = #{ignoreReason},
                acknowledged_at = #{acknowledgedAt},
                resolved_at = #{resolvedAt}
            WHERE id = #{id}
            """)
    int updateStatus(Map<String, Object> params);

    /**
     * 事件分页。
     *
     * <p>用 {@code LIMIT}/{@code OFFSET} 而不是游标：事件表的行数在可预见的规模内
     * （每天几十条），且列表要支持"跳到第 N 页"——游标分页给不了页码。
     *
     * <p>排序用 {@code from_ts DESC, id DESC}：加 {@code id} 是必须的。
     * 同一时刻可能有多个事件（同表不同检查周期），只按时间排会让**同一页在两次请求间
     * 顺序不稳定**——用户翻页时会看到重复或漏掉的行。
     */
    @Select("""
            <script>
            SELECT i.id, i.table_id AS tableId,
                   COALESCE(t.label, t.table_name) AS tableName,
                   i.severity, i.status, i.from_ts AS fromTs, i.to_ts AS toTs,
                   i.anomaly_count AS anomalyCount, i.title, i.ignore_reason AS ignoreReason,
                   i.last_pushed_at AS lastPushedAt, i.acknowledged_at AS acknowledgedAt,
                   i.resolved_at AS resolvedAt
            FROM gd_incident i
            -- 表名是处置起点。一次 JOIN 换掉前端的 N+1 次查询
            LEFT JOIN gd_table t ON t.id = i.table_id
            WHERE (#{status} IS NULL OR i.status = #{status})
              -- 关键字搜索：**在服务端做**。
              --
              -- 前端在"当前页内"过滤是另一种语义——搜到的永远只是这 20 条，
              -- 而用户以为搜的是全部。跨页的搜索结果与分页总数也对不上。
              --
              -- 覆盖四类人真的会输入的东西：
              --   表名（最常见的起点）、标题、事件编号、忽略原因
              <if test="keyword != null and keyword != ''">
                AND (
                  t.table_name LIKE CONCAT('%', #{keyword}, '%')
                  OR t.label LIKE CONCAT('%', #{keyword}, '%')
                  OR i.title LIKE CONCAT('%', #{keyword}, '%')
                  OR i.ignore_reason LIKE CONCAT('%', #{keyword}, '%')
                  OR CAST(i.id AS CHAR) = #{keyword}
                )
              </if>
            ORDER BY i.from_ts DESC, i.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<IncidentRow> selectIncidents(@Param("status") String status,
                                     @Param("keyword") String keyword,
                                     @Param("limit") int limit,
                                     @Param("offset") int offset);

    /** 总数。分页要它算页数，与上面的查询共用同一条件。 */
    @Select("""
            <script>
            SELECT COUNT(*)
            FROM gd_incident i
            LEFT JOIN gd_table t ON t.id = i.table_id
            WHERE (#{status} IS NULL OR i.status = #{status})
              <if test="keyword != null and keyword != ''">
                AND (
                  t.table_name LIKE CONCAT('%', #{keyword}, '%')
                  OR t.label LIKE CONCAT('%', #{keyword}, '%')
                  OR i.title LIKE CONCAT('%', #{keyword}, '%')
                  OR i.ignore_reason LIKE CONCAT('%', #{keyword}, '%')
                  OR CAST(i.id AS CHAR) = #{keyword}
                )
              </if>
            </script>
            """)
    long countIncidents(@Param("status") String status,
                        @Param("keyword") String keyword);

    // ── 反馈 ──

    @Insert("""
            INSERT INTO gd_feedback (incident_id, anomaly_id, check_id, type, reason, created_by)
            VALUES (#{incidentId}, #{anomalyId}, #{checkId}, #{type}, #{reason}, #{createdBy})
            """)
    int insertFeedback(Map<String, Object> params);

    @Select("""
            SELECT COUNT(*) FROM gd_feedback
            WHERE incident_id = #{incidentId} AND type = #{type}
            """)
    int countFeedback(@Param("incidentId") long incidentId, @Param("type") String type);

    // ── 审计 ──

    @Insert("""
            INSERT INTO gd_audit_log (actor, actor_id, action, target_type, target_id, detail)
            VALUES (#{actor}, #{actorId}, #{action}, #{targetType}, #{targetId}, #{detail})
            """)
    int insertAudit(Map<String, Object> params);
}
