package com.liusongboyy.guarddata.iam.role;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface RoleMapper {

    @Select("""
            SELECT id, tenant_id AS tenantId, code, name, category, description, enabled,
                   (SELECT COUNT(*) FROM iam_role_permission p WHERE p.role_id = r.id)
                       AS permissionCount
            FROM iam_role r
            WHERE tenant_id = #{tenant}
            ORDER BY category, id
            """)
    List<RoleRow> selectAll(@Param("tenant") String tenant);

    @Select("""
            SELECT id, tenant_id AS tenantId, code, name, category, description, enabled,
                   (SELECT COUNT(*) FROM iam_role_permission p WHERE p.role_id = r.id)
                       AS permissionCount
            FROM iam_role r
            WHERE tenant_id = #{tenant} AND code = #{code}
            """)
    RoleRow selectByCode(@Param("tenant") String tenant, @Param("code") String code);

    @Insert("""
            INSERT INTO iam_role (tenant_id, code, name, category, description, enabled)
            VALUES (#{tenant}, #{code}, #{name}, #{category}, #{description}, #{enabled})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertRole(Map<String, Object> params);
}
