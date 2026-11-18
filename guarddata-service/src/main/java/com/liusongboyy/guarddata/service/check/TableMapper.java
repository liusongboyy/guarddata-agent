package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * {@code gd_table} 的读。
 */
@Mapper
public interface TableMapper {

    /**
     * 列出接入的表。
     *
     * <p>带上检查数与数据源名：检查页的入口需要让人"看到有哪些表、
     * 每张表配了几条检查"——只给 id 等于让人盲选。
     *
     * @param datasourceId 只列这个数据源下的；null 表示全部
     */
    @Select("""
            <script>
            SELECT t.id, t.datasource_id AS datasourceId, t.schema_name AS schemaName,
                   t.table_name AS tableName, t.label, t.comment,
                   t.time_column AS timeColumn, t.partition_mode AS partitionMode,
                   t.is_snapshot AS snapshot, t.primary_key AS primaryKey,
                   t.sampling_json AS samplingJson, t.enabled,
                   -- **列顺序必须与 TableRow 的字段顺序一致**。
                   -- MyBatis 按位置映射 record，顺序错位的表现是
                   -- "invalid types (long,long,...)" 加一个 NPE —— 而那个
                   -- 报错完全不指向真实原因（字段顺序）
                   (SELECT COUNT(*) FROM gd_check c WHERE c.table_id = t.id) AS checkCount,
                   t.es_index_kind AS esIndexKind,
                   t.es_index_template AS esIndexTemplate,
                   t.es_date_format AS esDateFormat
            FROM gd_table t
            <where>
              <if test="datasourceId != null">t.datasource_id = #{datasourceId}</if>
            </where>
            ORDER BY t.datasource_id, t.table_name
            </script>
            """)
    List<TableRow> selectAll(@Param("datasourceId") Long datasourceId);

    @Select("""
            SELECT t.id, t.datasource_id AS datasourceId, t.schema_name AS schemaName,
                   t.table_name AS tableName, t.label, t.comment,
                   t.time_column AS timeColumn, t.partition_mode AS partitionMode,
                   t.is_snapshot AS snapshot, t.primary_key AS primaryKey,
                   t.sampling_json AS samplingJson, t.enabled,
                   -- **列顺序必须与 TableRow 的字段顺序一致**。
                   -- MyBatis 按位置映射 record，顺序错位的表现是
                   -- "invalid types (long,long,...)" 加一个 NPE —— 而那个
                   -- 报错完全不指向真实原因（字段顺序）
                   (SELECT COUNT(*) FROM gd_check c WHERE c.table_id = t.id) AS checkCount,
                   t.es_index_kind AS esIndexKind,
                   t.es_index_template AS esIndexTemplate,
                   t.es_date_format AS esDateFormat
            FROM gd_table t
            WHERE t.id = #{id}
            """)
    TableRow selectById(@Param("id") long id);
}
