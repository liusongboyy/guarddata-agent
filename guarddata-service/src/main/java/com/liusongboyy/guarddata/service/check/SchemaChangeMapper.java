package com.liusongboyy.guarddata.service.check;

import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector.Column;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * {@code gd_table_column}（列快照）与 {@code gd_schema_change}（变更历史）。
 */
@Mapper
public interface SchemaChangeMapper {

    /**
     * 接入时写下的列快照。
     *
     * <p>按 {@code ordinal_position} 排序：顺序变化本身就是要检测的东西，
     * 读出来时不能乱序。
     */
    /**
     * 接入时写下的列快照，**按真实列位置排序**。
     *
     * <h2>为什么按 id 排序而不是 ordinal_position</h2>
     *
     * <p>早先的版本把 {@code ordinal_position} 写死成 0（见 OnboardService
     * 的修复）。那些行按 {@code ordinal_position} 排序会退化成按列名排序，
     * 于是结构变更检查**每次都报「列顺序变化」**——一个恒假的告警。
     *
     * <p>{@code id} 是自增主键，而插入顺序就是预览返回的列顺序（即库里的
     * 原始顺序）。所以按 id 排既对旧数据成立，对新数据也成立。
     * 这里不再用 {@code ordinal_position}：它现在只是给人看的冗余字段。
     */
    @Select("""
            SELECT column_name, data_type, nullable, primary_key
            FROM gd_table_column
            WHERE table_id = #{tableId}
            ORDER BY id
            """)
    List<Column> selectSnapshot(@Param("tableId") long tableId);

    @Insert("""
            INSERT INTO gd_schema_change
                (table_id, change_type, column_name, before_value, after_value)
            VALUES
                (#{tableId}, #{changeType}, #{columnName}, #{beforeValue}, #{afterValue})
            """)
    int insertChange(Map<String, Object> params);
}
