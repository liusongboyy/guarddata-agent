package com.liusongboyy.guarddata.iam.permission;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RolePermissionMapper {

    /**
     * 某用户通过**所有启用中角色**获得的权限码。
     *
     * <p>用 DISTINCT：两个角色可能配了同一个码，重复值会让上层
     * {@code Set.copyOf} 抛异常，而症状是 401（看起来像令牌失效）。
     */
    @Select("""
            SELECT DISTINCT rp.code
            FROM iam_user_role ur
            JOIN iam_role r ON r.id = ur.role_id AND r.enabled = 1
            JOIN iam_role_permission rp ON rp.role_id = r.id
            WHERE ur.user_id = #{userId}
            """)
    List<String> selectCodesByUser(@Param("userId") long userId);

    @Select("""
            SELECT code FROM iam_role_permission WHERE role_id = #{roleId} ORDER BY code
            """)
    List<String> selectCodesByRole(@Param("roleId") long roleId);

    @Delete("DELETE FROM iam_role_permission WHERE role_id = #{roleId}")
    int deleteByRole(@Param("roleId") long roleId);

    @Insert("""
            INSERT INTO iam_role_permission (role_id, code) VALUES (#{roleId}, #{code})
            """)
    int insert(@Param("roleId") long roleId, @Param("code") String code);
}
