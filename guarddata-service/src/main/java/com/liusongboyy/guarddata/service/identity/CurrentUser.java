package com.liusongboyy.guarddata.service.identity;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.stereotype.Component;

/**
 * 当前请求的主体。
 *
 * <h2>为什么需要它，而不是各处直接读 SecurityContext</h2>
 *
 * <p>主体的用户名在两种地方取法不同：
 * <ul>
 *   <li>不透明令牌内省后，{@code getName()} 是 username（{@code DefaultOAuth2AuthenticatedPrincipal} 的行为）</li>
 *   <li>但审计要的是"内部 userId"与显示名，它们在 attributes 里</li>
 * </ul>
 *
 * <p>把这个差异收在一处，比让每个 Controller 自己记住"该取哪个字段"可靠。
 * 取错的症状是审计里记的是 {@code userId=null} 或一串数字当用户名，
 * 而它不影响功能，所以很久都不会被发现。
 */
@Component
public class CurrentUser {

    /** 登录名。审计与展示用。 */
    public String username() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
            // 走到这里说明配置漏了：这个服务里每个接口都该要求登录。
            // 抛异常而不是返回 "anonymous"——后者会让审计里出现一条
            // 看起来合法的记录，而它背后的请求其实没有身份
            throw new IllegalStateException("当前请求没有已认证的主体");
        }
        return auth.getName();
    }

    /** 内部用户 id。审计用；取不到时返回 {@code null}（老令牌可能没这个字段）。 */
    public Long userId() {
        Object v = attribute("userId");
        if (v instanceof Number n) {
            return n.longValue();
        }
        return null;
    }

    /** 显示名。取不到时回落成登录名。 */
    public String displayName() {
        Object v = attribute("displayName");
        return v == null ? username() : String.valueOf(v);
    }

    public boolean hasPermission(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return false;
        }
        String expected = "PERM_" + code;
        return auth.getAuthorities().stream()
                .anyMatch(a -> expected.equals(a.getAuthority()));
    }

    private Object attribute(String name) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OAuth2AuthenticatedPrincipal p) {
            return p.getAttribute(name);
        }
        return null;
    }
}
