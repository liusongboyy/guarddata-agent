package com.liusongboyy.guarddata.iam.web;

import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.iam.permission.PermissionCatalog;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理面的最小探针：M0 阶段用来验证功能权限判定真的生效。
 *
 * <h2>为什么 M0 就要它</h2>
 *
 * <p>"功能权限能判对"是 M0 的出口标准之一，而它无法靠读代码确认——
 * {@code @PreAuthorize} 拼错一个码、或者 {@code @EnableMethodSecurity} 漏了，
 * 表现都是"永远不会被拒绝"。一个能返回 403 的端点是最直接的证据。
 *
 * <p>M1 起这些路径会被真实的业务控制器取代，届时这个类整体删除。
 *
 * <h2>类级默认拒绝</h2>
 *
 * <p>类上不加 {@code @PreAuthorize}，每个方法各自声明。
 * "类级允许、方法级收紧"的写法漏一个方法就多一个后门，
 * 而漏掉的那个方法不会有任何症状。
 */
@RestController
@RequestMapping("/iam/admin")
public class AdminProbeController {

    /** 权限目录：角色配置界面的数据源。 */
    @GetMapping("/permissions")
    @PreAuthorize("@perm.has('" + PermissionCatalog.IAM_ROLES_PERMISSIONS + "')")
    public Result<Map<String, Object>> permissions() {
        return Result.success(Map.of(
                "tree", PermissionCatalog.TREE,
                "allCodes", PermissionCatalog.allCodes(),
                "adminPageCodes", PermissionCatalog.adminPageCodes()));
    }

    /** 需要一个管理台权限的探针。 */
    @GetMapping("/probe/admin")
    @PreAuthorize("@perm.hasAny('" + PermissionCatalog.IAM_USERS
            + "', '" + PermissionCatalog.IAM_ROLES + "')")
    public Result<Map<String, Object>> probeAdmin() {
        return Result.success(Map.of("ok", true, "scope", "iam.admin"));
    }

    /** 需要一个数据质量权限的探针。**只有超管现在能过**——data_steward 角色还没授给任何人。 */
    @GetMapping("/probe/guard")
    @PreAuthorize("@perm.has('" + PermissionCatalog.GUARD_ADMIN_TABLES + "')")
    public Result<Map<String, Object>> probeGuard() {
        return Result.success(Map.of("ok", true, "scope", "guard.admin"));
    }

    /**
     * 需要一个**不存在于目录**的权限码的探针。
     *
     * <p>它永远应该 403。用途：证明"判定不是一律放行"——
     * 如果这个也过了，说明 {@code @PreAuthorize} 根本没生效
     * （最常见原因是漏了 {@code @EnableMethodSecurity}）。
     */
    @GetMapping("/probe/never")
    @PreAuthorize("@perm.has('guard.does.not.exist')")
    public Result<Map<String, Object>> probeNever() {
        return Result.success(Map.of("shouldNeverHappen", true));
    }

    /** 不需要权限，只需登录。供对照。 */
    @GetMapping("/probe/authenticated")
    public Result<List<String>> probeAuthenticated() {
        return Result.success(List.of("ok"));
    }
}
