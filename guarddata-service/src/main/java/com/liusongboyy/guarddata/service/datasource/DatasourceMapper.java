package com.liusongboyy.guarddata.service.datasource;

import com.liusongboyy.guarddata.engine.datasource.DatasourceDef;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 数据源的读写。
 *
 * <h2>密码永远不出现在列表查询里</h2>
 *
 * <p>{@link #selectAll()} 与 {@link #selectEnabled()} 都**不查 password_enc**。
 * 密码只由 {@link #selectPasswordEnc(long)} 单独取——
 * 让它出现在一个会被列表展示、缓存、写日志的对象里，是长期风险。
 * 「只进不出」不是靠接口层不返回，是靠这一层就取不到。
 */
@Mapper
public interface DatasourceMapper {

    /**
     * 全部数据源，**含未启用的**。供管理面用。
     *
     * <p>管理面必须能看到停用的——否则管理员停用一个源之后就再也找不到它了。
     */
    @Select("""
            SELECT id, name, db_type AS dbType, driver_class AS driverClass,
                   url, username, enabled
            FROM gd_datasource
            ORDER BY id
            """)
    List<DatasourceDef> selectAll();

    @Select("""
            SELECT id, name, db_type AS dbType, driver_class AS driverClass,
                   url, username, enabled
            FROM gd_datasource
            WHERE enabled = 1
            ORDER BY id
            """)
    List<DatasourceDef> selectEnabled();

    @Select("""
            SELECT id, name, db_type AS dbType, driver_class AS driverClass,
                   url, username, enabled
            FROM gd_datasource
            WHERE id = #{id}
            """)
    DatasourceDef selectById(@Param("id") long id);

    /** 加密密码。**只在这里出现。** */
    @Select("SELECT password_enc FROM gd_datasource WHERE id = #{id}")
    String selectPasswordEnc(@Param("id") long id);

    @Select("SELECT COUNT(*) FROM gd_datasource WHERE name = #{name}")
    int countByName(@Param("name") String name);

    @Select("SELECT id FROM gd_datasource WHERE name = #{name}")
    Long findIdByName(@Param("name") String name);

    @Insert("""
            INSERT INTO gd_datasource
                (name, db_type, driver_class, url, username, password_enc, enabled, created_by)
            VALUES
                (#{name}, #{dbType}, #{driverClass}, #{url}, #{username}, #{passwordEnc},
                 #{enabled}, #{createdBy})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Map<String, Object> params);

    /**
     * 更新。{@code passwordEnc} 为 {@code null} 表示"不改密码"。
     *
     * <p>为什么用 {@code COALESCE} 而不是在 Java 里拼两条不同的 SQL：
     * 拼两条意味着"改密码"与"不改密码"走两条路径，而路径分叉后
     * 总有一条会被漏改。用 SQL 表达这个条件，只有一处。
     *
     * <p><strong但不等于"传空串也不改"</strong>：任何非 null 值都会被写入。
     * 所以调用方要显式区分"不改"（null）与"改成空密码"（""）。
     */
    @Update("""
            UPDATE gd_datasource
            SET name = #{name},
                db_type = #{dbType},
                driver_class = #{driverClass},
                url = #{url},
                username = #{username},
                password_enc = COALESCE(#{passwordEnc}, password_enc),
                enabled = #{enabled},
                updated_by = #{updatedBy}
            WHERE id = #{id}
            """)
    int update(Map<String, Object> params);

    @Delete("DELETE FROM gd_datasource WHERE id = #{id}")
    int delete(@Param("id") long id);

    /** 该数据源下已接入几张表。删除前要提示。 */
    @Select("SELECT COUNT(*) FROM gd_table WHERE datasource_id = #{id}")
    int countTables(@Param("id") long id);
}
