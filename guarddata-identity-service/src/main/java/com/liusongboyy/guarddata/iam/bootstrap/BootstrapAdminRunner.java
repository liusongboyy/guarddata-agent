package com.liusongboyy.guarddata.iam.bootstrap;

import com.liusongboyy.guarddata.iam.config.IamProperties;
import com.liusongboyy.guarddata.iam.permission.PermissionCatalog;
import com.liusongboyy.guarddata.iam.permission.RolePermissionMapper;
import com.liusongboyy.guarddata.iam.role.RoleMapper;
import com.liusongboyy.guarddata.iam.role.RoleRow;
import com.liusongboyy.guarddata.iam.user.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 建第一个能登录的账号。
 *
 * <h2>为什么必须在启动时跑，而不是靠 SQL 脚本</h2>
 *
 * <p>密码要用 BCrypt 哈希，而哈希每次都不同——把哈希写进 SQL 脚本，
 * 意味着同一个初始密码在仓库里以"固定值"存在，且没人知道它是哪个密码的哈希。
 *
 * <h2>只在缺失时创建</h2>
 *
 * <p>已经存在就完全不动，包括不重置密码。覆盖式 bootstrap 会让**每次重启
 * 都把管理员密码改回默认值**——这是一个真实发生过的漏洞形态。
 *
 * <h2>必须打印核对报告</h2>
 *
 * <p>首次部署最常见的失败是"建了角色但没授出去"，表现是所有人进不去管理台，
 * 而报错在启动日志之外（点登录才 403）。所以这里把关键事实直接打出来：
 * 有几个超管持有者、内建角色是否就绪。
 */
@Component
public class BootstrapAdminRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);

    /** 内置超管与数据管理员两个角色的显示名。 */
    private static final String DATA_STEWARD_ROLE = "data_steward";
    private static final String DATA_STEWARD_NAME = "数据管理员";

    private final IamProperties properties;
    private final UserMapper users;
    private final RoleMapper roles;
    private final RolePermissionMapper rolePermissions;
    private final PasswordEncoder encoder;
    private final JdbcTemplate jdbc;

    /** 初始管理员账号。密码必须由环境变量给，不给就不建。 */
    private final String adminUsername;
    private final String adminPassword;

    public BootstrapAdminRunner(IamProperties properties, UserMapper users, RoleMapper roles,
                                RolePermissionMapper rolePermissions, PasswordEncoder encoder,
                                JdbcTemplate jdbc,
                                @org.springframework.beans.factory.annotation.Value(
                                        "${iam.bootstrap.admin-username:}") String adminUsername,
                                @org.springframework.beans.factory.annotation.Value(
                                        "${iam.bootstrap.admin-password:}") String adminPassword) {
        this.properties = properties;
        this.users = users;
        this.roles = roles;
        this.rolePermissions = rolePermissions;
        this.encoder = encoder;
        this.jdbc = jdbc;
        this.adminUsername = adminUsername;
        this.adminPassword = adminPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        ensureTenant();
        ensureRole(PermissionCatalog.BUILTIN_SUPER_ROLE,
                PermissionCatalog.BUILTIN_SUPER_ROLE_NAME, "ADMIN",
                "内置超级管理员：自动拥有全部功能权限，不可编辑、不可停用。用于兜底。");
        RoleRow steward = ensureRole(DATA_STEWARD_ROLE, DATA_STEWARD_NAME, "ADMIN",
                "数据管理员：配置数据源、接入表、配检查、处理异常。");
        seedStewardPermissions(steward);

        if (adminUsername == null || adminUsername.isBlank()
                || adminPassword == null || adminPassword.isBlank()) {
            log.warn("未提供 iam.bootstrap.admin-username / admin-password，跳过首个管理员创建。"
                    + "首次部署需要建一个账号，否则没人能登录。");
        } else {
            createAdminIfAbsent();
        }

        report();
    }

    private void ensureTenant() {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM iam_tenant WHERE id = ?", Integer.class, properties.getTenant());
        if (n != null && n == 0) {
            jdbc.update("INSERT INTO iam_tenant (id, name) VALUES (?, ?)",
                    properties.getTenant(), "默认租户");
            log.info("已创建租户：{}", properties.getTenant());
        }
    }

    private RoleRow ensureRole(String code, String name, String category, String description) {
        RoleRow existing = roles.selectByCode(properties.getTenant(), code);
        if (existing != null) {
            return existing;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("tenant", properties.getTenant());
        params.put("code", code);
        params.put("name", name);
        params.put("category", category);
        params.put("description", description);
        params.put("enabled", true);
        roles.insertRole(params);
        log.info("已创建角色：{}（{}）", code, name);
        return roles.selectByCode(properties.getTenant(), code);
    }

    /**
     * 给「数据管理员」预置权限。
     *
     * <p>只在**一条都没配**时预置。已经配过就完全不动——
     * 否则管理员按需收窄之后，重启会把收窄的部分又加回来。
     *
     * <p>不播种 super_admin：它在代码里展开为全部权限，写进表反而不一致。
     */
    private void seedStewardPermissions(RoleRow steward) {
        if (steward == null || steward.permissionCount() > 0) {
            return;
        }
        int n = 0;
        for (String code : PermissionCatalog.dataStewardPreset()) {
            rolePermissions.insert(steward.id(), code);
            n++;
        }
        log.info("已为「{}」预置 {} 项权限", DATA_STEWARD_NAME, n);
    }

    private void createAdminIfAbsent() {
        if (users.selectByUsername(properties.getTenant(), adminUsername) != null) {
            log.info("管理员账号 {} 已存在，未改动（不重置密码）", adminUsername);
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("tenant", properties.getTenant());
        params.put("username", adminUsername);
        params.put("passwordHash", encoder.encode(adminPassword));
        params.put("displayName", "超级管理员");
        params.put("status", "ACTIVE");
        users.insertUser(params);

        Long userId = ((Number) params.get("id")).longValue();
        Long superRoleId = roles.selectByCode(properties.getTenant(),
                PermissionCatalog.BUILTIN_SUPER_ROLE).id();
        // **用 NOT EXISTS 而不是 INSERT IGNORE**：租户级授予的 org_id 是 NULL，
        // 而 MySQL 唯一键里 NULL 互不相等——INSERT IGNORE 会每次插一行重复
        jdbc.update("""
                INSERT INTO iam_user_role (user_id, role_id, org_id)
                SELECT ?, ?, NULL FROM DUAL
                WHERE NOT EXISTS (
                    SELECT 1 FROM iam_user_role
                    WHERE user_id = ? AND role_id = ? AND org_id IS NULL
                )
                """, userId, superRoleId, userId, superRoleId);

        log.warn("已创建初始管理员 {}。**请立刻登录并改密码**——"
                + "这个密码来自环境变量，可能留在 shell 历史或部署配置里。", adminUsername);
    }

    /**
     * 核对报告。
     *
     * <p>把它做成日志而不是只在启动时"看一眼"：容器化部署里没人看启动日志，
     * 而"超管持有者数为 0"是一个必须在部署流水线里能被 grep 到的事实。
     */
    private void report() {
        Integer superHolders = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM iam_user_role ur
                JOIN iam_role r ON r.id = ur.role_id
                JOIN iam_user u ON u.id = ur.user_id
                WHERE r.code = ? AND r.enabled = 1 AND u.status = 'ACTIVE'
                """, Integer.class, PermissionCatalog.BUILTIN_SUPER_ROLE);

        log.info("──────── IAM 启动核对 ────────");
        log.info("租户：{}", properties.getTenant());
        log.info("功能权限目录：{} 项", PermissionCatalog.allCodes().size());
        log.info("超级管理员持有者数：{}（必须 >= 1，否则没人能进管理台）",
                superHolders == null ? 0 : superHolders);
        log.info("─────────────────────────────");

        if (superHolders == null || superHolders == 0) {
            log.warn("没有任何启用中的超级管理员！请设置 iam.bootstrap.admin-username / "
                    + "admin-password 后重启，或手工在 iam_user_role 里授予 super_admin。");
        }
    }
}
