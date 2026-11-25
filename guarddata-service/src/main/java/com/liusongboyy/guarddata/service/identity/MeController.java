package com.liusongboyy.guarddata.service.identity;

import com.liusongboyy.guarddata.common.core.result.Result;
import com.liusongboyy.guarddata.service.permission.GuardPermissionCatalog;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 当前主体：界面据此决定显示哪些入口与按钮。
 *
 * <h2>为什么不由网关的 {@code /bff/me} 回答</h2>
 *
 * <p>那个端点回显的是<b>登录那一刻</b>抓到的属性（会话里存着的 {@code OAuth2User}）。
 * 管理员改完权限，用户不重新登录就看不到任何变化——界面会一直藏着该出现的按钮，
 * 而点旧按钮又会 403。
 *
 * <p>本端点读的是令牌内省结果（30 秒缓存），与 {@code @PreAuthorize("@perm.has(...)")}
 * <b>同源</b>，所以"界面看到的"与"点下去能不能成"一致。
 */
@RestController
public class MeController {

    private static final String PERM_PREFIX = "PERM_";

    private final CurrentUser currentUser;

    public MeController(CurrentUser currentUser) {
        this.currentUser = currentUser;
    }

    @GetMapping("/api/guard/me")
    public Result<Map<String, Object>> me(Authentication authentication) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("username", currentUser.username());
        out.put("displayName", currentUser.displayName());
        out.put("userId", currentUser.userId());
        out.put("roles", roles(authentication));
        Set<String> permissions = permissions(authentication);
        out.put("permissions", permissions);
        // 「有任一管理页权限就能进管理台」。判据与前端 permissions.ts 一致
        out.put("canConfig", GuardPermissionCatalog.adminPageCodes().stream()
                .anyMatch(permissions::contains));
        return Result.success(out);
    }

    private static Set<String> permissions(Authentication auth) {
        Set<String> out = new LinkedHashSet<>();
        if (auth == null || auth.getAuthorities() == null) {
            return out;
        }
        auth.getAuthorities().forEach(a -> {
            String code = a.getAuthority();
            if (code.startsWith(PERM_PREFIX)) {
                out.add(code.substring(PERM_PREFIX.length()));
            }
        });
        return out;
    }

    private static Set<String> roles(Authentication auth) {
        Set<String> out = new LinkedHashSet<>();
        if (auth != null && auth.getPrincipal() instanceof OAuth2AuthenticatedPrincipal p) {
            Object v = p.getAttribute("roles");
            if (v instanceof java.util.Collection<?> c) {
                c.forEach(r -> out.add(String.valueOf(r)));
            }
        }
        return out;
    }
}
