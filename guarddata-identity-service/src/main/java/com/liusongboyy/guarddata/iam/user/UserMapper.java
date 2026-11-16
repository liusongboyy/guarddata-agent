package com.liusongboyy.guarddata.iam.user;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 用户的读写。
 *
 * <p>insert 用 Map 参数是为了回填自增主键：MyBatis 的 {@code keyProperty}
 * 只能写入可变对象，而本项目的行模型习惯用 record。
 */
@Mapper
public interface UserMapper {

    @Select("""
            SELECT id, username, password_hash AS passwordHash, display_name AS displayName,
                   status, token_version AS tokenVersion
            FROM iam_user
            WHERE tenant_id = #{tenant} AND username = #{username}
            """)
    UserRow selectByUsername(@Param("tenant") String tenant, @Param("username") String username);

    @Select("""
            SELECT id, username, password_hash AS passwordHash, display_name AS displayName,
                   status, token_version AS tokenVersion
            FROM iam_user
            WHERE id = #{id}
            """)
    UserRow selectById(@Param("id") long id);

    /**
     * 启用中的角色码。停用角色不参与鉴权。
     */
    @Select("""
            SELECT r.code
            FROM iam_user_role ur
            JOIN iam_role r ON r.id = ur.role_id
            WHERE ur.user_id = #{userId} AND r.enabled = 1
            ORDER BY r.code
            """)
    List<String> selectRoleCodes(@Param("userId") long userId);

    @Insert("""
            INSERT INTO iam_user (tenant_id, username, password_hash, display_name, status)
            VALUES (#{tenant}, #{username}, #{passwordHash}, #{displayName}, #{status})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertUser(Map<String, Object> params);

    /**
     * 改密码/改状态时 {@code token_version + 1}。
     *
     * <p>不做这一步的后果：已签发的不透明令牌仍在 TTL 内可用，
     * 改了密码等于没改——攻击者手里的令牌还能继续用最多 30 分钟。
     */
    @Update("""
            UPDATE iam_user
            SET display_name = #{displayName}, status = #{status},
                token_version = token_version + 1
            WHERE id = #{id}
            """)
    int updateUser(@Param("id") long id,
                   @Param("displayName") String displayName,
                   @Param("status") String status);

    @Update("""
            UPDATE iam_user
            SET password_hash = #{passwordHash}, token_version = token_version + 1
            WHERE id = #{id}
            """)
    int updatePassword(@Param("id") long id, @Param("passwordHash") String passwordHash);

    @Select("""
            SELECT id, username, display_name AS displayName, status,
                   created_at AS createdAt
            FROM iam_user
            WHERE tenant_id = #{tenant}
            ORDER BY id
            """)
    List<Map<String, Object>> selectAll(@Param("tenant") String tenant);
}
