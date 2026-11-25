package com.liusongboyy.guarddata.service.check;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Delete;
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
            SELECT t.id, t.datasource_id AS datasourceId,
                   -- 数据源名与类型：表清单要按数据源分组与筛选。
                   -- LEFT JOIN：数据源被删后表仍在，不该从清单里消失
                   d.name AS datasourceName, d.db_type AS datasourceType,
                   t.schema_name AS schemaName,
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
            LEFT JOIN gd_datasource d ON d.id = t.datasource_id
            <where>
              <if test="datasourceId != null">t.datasource_id = #{datasourceId}</if>
            </where>
            ORDER BY t.datasource_id, t.table_name
            </script>
            """)
    List<TableRow> selectAll(@Param("datasourceId") Long datasourceId);

    @Select("""
            SELECT t.id, t.datasource_id AS datasourceId,
                   -- 数据源名与类型：表清单要按数据源分组与筛选。
                   -- LEFT JOIN：数据源被删后表仍在，不该从清单里消失
                   d.name AS datasourceName, d.db_type AS datasourceType,
                   t.schema_name AS schemaName,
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
            LEFT JOIN gd_datasource d ON d.id = t.datasource_id
            WHERE t.id = #{id}
            """)
    TableRow selectById(@Param("id") long id);
    // ── 移除接入 ──

    /**
     * 该表下的检查数。
     *
     * <p>移除前要问：有检查就不能删表——检查是配置，而配置可以在界面上
     * 逐条删掉；静默级联删掉 8 条检查等于"点了一下，监控全没了"，
     * 而人以为自己只是移除了一张表。
     */
    @Select("SELECT COUNT(*) FROM gd_check WHERE table_id = #{id}")
    int countChecks(@Param("id") long id);

    /**
     * 该表的异常数（含已合并进事件的）。
     *
     * <p>非零就拒绝删除：异常是**判定过的事实**，删掉表等于让
     * "上个月这张表有没有报过"永远无法回答。
     */
    @Select("SELECT COUNT(*) FROM gd_anomaly WHERE table_id = #{id}")
    int countAnomalies(@Param("id") long id);

    /** 该表的事件数。与异常同理——事件是给人看过的结论，不能因为移除接入而消失。 */
    @Select("SELECT COUNT(*) FROM gd_incident WHERE table_id = #{id}")
    int countIncidents(@Param("id") long id);

    /**
     * 删除已接入的表与它的列快照。
     *
     * <p>列快照（{@code gd_table_column}）跟着表走：没有表就没有列，
     * 留着只会让"下次接入同一张表"读到过期的画像。
     */
    @Delete("""
            DELETE FROM gd_table_column WHERE table_id = #{id};
            """)
    int deleteColumns(@Param("id") long id);

    @Delete("DELETE FROM gd_table WHERE id = #{id}")
    int delete(@Param("id") long id);
}
