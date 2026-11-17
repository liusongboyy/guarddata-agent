package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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
}
