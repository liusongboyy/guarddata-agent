package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * {@code gd_table} 的读。
 */
@Mapper
public interface TableMapper {

    @Select("""
            SELECT id, datasource_id AS datasourceId, schema_name AS schemaName,
                   table_name AS tableName, time_column AS timeColumn,
                   partition_mode AS partitionMode, is_snapshot AS snapshot,
                   primary_key AS primaryKey, sampling_json AS samplingJson, enabled
            FROM gd_table
            WHERE id = #{id}
            """)
    TableRow selectById(@Param("id") long id);
}
