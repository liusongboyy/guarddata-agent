package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code gd_check} 的读写。
 */
@Mapper
public interface CheckMapper {

    @Select("""
            SELECT id, table_id AS tableId, name, kind, column_name AS columnName,
                   metric_json AS metricJson, detect_json AS detectJson, caliber,
                   severity, schedule_json AS scheduleJson, sample_json AS sampleJson,
                   enabled, source
            FROM gd_check
            WHERE id = #{id}
            """)
    CheckRow selectById(@Param("id") long id);

    @Select("""
            SELECT id, table_id AS tableId, name, kind, column_name AS columnName,
                   metric_json AS metricJson, detect_json AS detectJson, caliber,
                   severity, schedule_json AS scheduleJson, sample_json AS sampleJson,
                   enabled, source
            FROM gd_check
            WHERE table_id = #{tableId}
            ORDER BY id
            """)
    List<CheckRow> selectByTable(@Param("tableId") long tableId);

    /** 启用的检查。手工触发时用它确认检查可跑。 */
    @Select("""
            SELECT COUNT(*) FROM gd_check WHERE id = #{id} AND enabled = 1
            """)
    int countEnabled(@Param("id") long id);

    @Insert("""
            INSERT INTO gd_check
                (table_id, name, kind, column_name, metric_json, detect_json, caliber,
                 severity, schedule_json, sample_json, enabled, source, created_by)
            VALUES
                (#{tableId}, #{name}, #{kind}, #{columnName}, #{metricJson}, #{detectJson},
                 #{caliber}, #{severity}, #{scheduleJson}, #{sampleJson}, #{enabled},
                 #{source}, #{createdBy})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Map<String, Object> params);

    @org.apache.ibatis.annotations.Update("""
            UPDATE gd_check
            SET name = #{name}, column_name = #{columnName}, metric_json = #{metricJson},
                detect_json = #{detectJson}, caliber = #{caliber}, severity = #{severity},
                schedule_json = #{scheduleJson}, enabled = #{enabled}, updated_by = #{updatedBy}
            WHERE id = #{id}
            """)
    int update(Map<String, Object> params);

    @org.apache.ibatis.annotations.Delete("DELETE FROM gd_check WHERE id = #{id}")
    int delete(@Param("id") long id);

    @Select("SELECT COUNT(*) FROM gd_check_run WHERE check_id = #{id}")
    int countRuns(@Param("id") long id);

    /**
     * 取一张表某列的 data_type。
     *
     * <p>对 ES 数据源，接入时把 DESCRIBE 返回的 mapping（{@code text} /
     * {@code keyword} / {@code long} …）存进 {@code data_type}。
     * 渲染器要靠它决定是否改用 {@code .keyword} 子字段——
     * ES 的 text 字段被分词，直接比较会**静默返回 0 行**。
     *
     * @return 列类型；没有该列时 null
     */
    @Select("""
            SELECT data_type FROM gd_table_column
            WHERE table_id = #{tableId} AND column_name = #{columnName}
            """)
    String selectColumnType(@Param("tableId") long tableId,
                           @Param("columnName") String columnName);

    /**
     * 所有启用的检查。调度器每轮都要它。
     *
     * <p>不带分页：检查是配置项，数量在百级。分页会让"这一轮漏了几条"变成
     * 一个需要额外解释的问题。
     *
     * <p>{@code schedule_json} 必须带回来——调度要靠它判断该不该跑。
     */
    @Select("""
            SELECT c.id, c.table_id AS tableId, c.name, c.kind, c.column_name AS columnName,
                   c.metric_json AS metricJson, c.detect_json AS detectJson, c.caliber,
                   c.severity, c.schedule_json AS scheduleJson, c.sample_json AS sampleJson,
                   c.enabled, c.source
            FROM gd_check c
            JOIN gd_table t ON t.id = c.table_id
            WHERE c.enabled = 1
              AND t.enabled = 1
            ORDER BY c.id
            """)
    List<CheckRow> selectAllEnabled();

    /**
     * 这条检查在某个业务时间是否已经跑过。
     *
     * <p><b>调度去重的唯一依据。</b>用它而不是"内存里记着跑过没有"：
     * 多实例部署时内存去重会漏——两个实例各跑一遍，而
     * {@code gd_check_run} 的唯一键会让第二次覆盖第一次，
     * 于是"重复执行"看起来像"只跑了一次"，只是耗时翻倍。
     */
    @Select("""
            SELECT COUNT(*) FROM gd_check_run WHERE check_id = #{checkId} AND ts = #{ts}
            """)
    int countRunsAt(@Param("checkId") long checkId, @Param("ts") LocalDateTime ts);
}
