package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Map;

/** {@code gd_enum_set_snapshot} 的读写。 */
@Mapper
public interface EnumSetMapper {

    /**
     * 严格早于 {@code before} 的最近一次集合快照。
     *
     * <p>**严格早于**而不是"包含当期"：拿当期自己当基准等于
     * 让它与自己比，永远不变。
     */
    @Select("""
            SELECT values_enc AS valuesEnc, cardinality, ts
            FROM gd_enum_set_snapshot
            WHERE check_id = #{checkId} AND ts < #{before}
            ORDER BY ts DESC
            LIMIT 1
            """)
    Snapshot selectLatestBefore(@Param("checkId") long checkId,
                               @Param("before") LocalDateTime before);

    @Insert("""
            INSERT INTO gd_enum_set_snapshot
                (check_id, ts, collected_at, cardinality, values_enc, run_id)
            VALUES
                (#{checkId}, #{ts}, #{collectedAt}, #{cardinality}, #{valuesEnc}, #{runId})
            ON DUPLICATE KEY UPDATE
                collected_at = VALUES(collected_at),
                cardinality = VALUES(cardinality),
                values_enc = VALUES(values_enc),
                run_id = VALUES(run_id)
            """)
    int upsert(Map<String, Object> params);

    record Snapshot(String valuesEnc, int cardinality, LocalDateTime ts) {
    }
}
