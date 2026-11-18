package com.liusongboyy.guarddata.service.onboard;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 接入向导的写库与查重。
 */
@Mapper
public interface OnboardMapper {

    /** 该数据源下已接入的表名（小写）。预览列表要排除它们。 */
    @Select("""
            SELECT LOWER(table_name) FROM gd_table WHERE datasource_id = #{datasourceId}
            """)
    List<String> selectOnboardedTables(@Param("datasourceId") long datasourceId);

    /**
     * 这张表是否已接入。
     *
     * <p>用 {@code <=>} 而不是 {@code =} 比 schema：MySQL 的
     * {@code NULL = NULL} 是 NULL（不成立），而 {@code <=>} 是 NULL 安全的等值。
     * 用 {@code =} 的后果是"schema 为空"的表永远查不到重复——
     * 而 {@code gd_table} 的唯一键里 NULL 也互不相等，两边都拦不住。
     */
    @Select("""
            SELECT COUNT(*) FROM gd_table
            WHERE datasource_id = #{datasourceId}
              AND schema_name <=> #{schema}
              AND table_name = #{table}
            """)
    int countByTable(@Param("datasourceId") long datasourceId,
                     @Param("schema") String schema,
                     @Param("table") String table);

    @Insert("""
            INSERT INTO gd_table
                (datasource_id, schema_name, table_name, label, comment, time_column,
                 partition_mode, is_snapshot, primary_key,
                 es_index_kind, es_index_template, es_date_format,
                 enabled, created_by)
            VALUES
                (#{datasourceId}, #{schemaName}, #{tableName}, #{label}, #{comment},
                 #{timeColumn}, #{partitionMode}, #{isSnapshot}, #{primaryKey},
                 #{esIndexKind}, #{esIndexTemplate}, #{esDateFormat},
                 1, #{createdBy})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertTable(Map<String, Object> params);

    @Insert("""
            INSERT INTO gd_table_column
                (table_id, column_name, ordinal_position, data_type, nullable, primary_key,
                 comment, distinct_count, null_count, total_rows, dimension_candidate,
                 dimension_rank, dimension_selected)
            VALUES
                (#{tableId}, #{columnName}, #{ordinalPosition}, #{dataType}, #{nullable},
                 #{primaryKey}, #{comment}, #{distinctCount}, #{nullCount}, #{totalRows},
                 #{dimensionCandidate}, #{dimensionRank}, #{dimensionSelected})
            """)
    int insertColumn(Map<String, Object> params);

    @Insert("""
            INSERT INTO gd_check
                (table_id, name, kind, column_name, metric_json, detect_json, caliber,
                 severity, schedule_json, enabled, source, created_by)
            VALUES
                (#{tableId}, #{name}, #{kind}, #{columnName}, #{metricJson}, #{detectJson},
                 #{caliber}, #{severity}, #{scheduleJson}, 1, 'SUGGESTED', #{createdBy})
            """)
    int insertCheck(Map<String, Object> params);
}
