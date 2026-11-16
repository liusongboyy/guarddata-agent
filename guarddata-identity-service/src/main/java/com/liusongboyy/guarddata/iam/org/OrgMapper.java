package com.liusongboyy.guarddata.iam.org;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface OrgMapper {

    @Select("""
            SELECT id, tenant_id AS tenantId, parent_id AS parentId, code, name,
                   path, code_path AS codePath, sort_no AS sortNo, enabled
            FROM iam_org
            WHERE tenant_id = #{tenant}
            ORDER BY sort_no, id
            """)
    List<OrgRow> selectAll(@Param("tenant") String tenant);

    @Select("""
            SELECT o.id, o.tenant_id AS tenantId, o.parent_id AS parentId, o.code, o.name,
                   o.path, o.code_path AS codePath, o.sort_no AS sortNo, o.enabled
            FROM iam_org o
            JOIN iam_user_org uo ON uo.org_id = o.id
            WHERE uo.user_id = #{userId}
            ORDER BY uo.is_primary DESC, o.id
            LIMIT 1
            """)
    OrgRow selectPrimaryByUser(@Param("userId") long userId);

    /**
     * 该用户所属**全部**组织的物化路径，主组织在前。
     *
     * <p>兼岗（同时管两个大区）时权限要取并集；只取主组织会让一半数据凭空消失。
     * 不含已停用的组织——停用的组织不该继续产生权限。
     */
    @Select("""
            SELECT o.path
            FROM iam_org o
            JOIN iam_user_org uo ON uo.org_id = o.id
            WHERE uo.user_id = #{userId} AND o.enabled = 1
            ORDER BY uo.is_primary DESC, o.id
            """)
    List<String> selectOrgPathsByUser(@Param("userId") long userId);

    /**
     * 该用户所属全部组织的**编码**物化路径。与 {@link #selectOrgPathsByUser} 一一对应。
     */
    @Select("""
            SELECT o.code_path
            FROM iam_org o
            JOIN iam_user_org uo ON uo.org_id = o.id
            WHERE uo.user_id = #{userId} AND o.enabled = 1
              AND o.code_path IS NOT NULL AND o.code_path <> ''
            ORDER BY uo.is_primary DESC, o.id
            """)
    List<String> selectOrgCodePathsByUser(@Param("userId") long userId);
}
