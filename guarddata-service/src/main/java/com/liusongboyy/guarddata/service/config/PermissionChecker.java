package com.liusongboyy.guarddata.service.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/**
 * {@code @PreAuthorize("@perm.has('...')")} 背后的判定。
 *
 * <h2>与 IAM 侧的同名类不是一回事，这是刻意的</h2>
 *
 * <p>两个系统里都有 {@code @perm}，但它们的**数据来源**完全不同：
 *
 * <table>
 *   <tr><th></th><th>IAM 的 {@code @perm}</th><th>本类</th></tr>
 *   <tr><td>数据来源</td><td>查库（{@code EffectivePermissionResolver}）</td>
 *       <td>令牌内省注入的 {@code PERM_*} authority</td></tr>
 *   <tr><td>为什么</td><td>IAM 是权限的**事实来源**，必须读最新</td>
 *       <td>service 只是**消费方**，不该自己查库判断权限</td></tr>
 * </table>
 *
 * <p>如果 service 也去查 IAM 的库或接口，就出现了第二个权限判定点——
 * 而两个判定点迟早会不一致，且不一致的方向不可预测。
 * 这里的判据只有一条：<b>内省回来的权限码里有没有它</b>。
 *
 * <h2>权限变更的生效延迟</h2>
 *
 * <p>由内省缓存决定（默认 30 秒）。这是可接受的：改完权限 30 秒后生效，
 * 而换来的是每次 API 调用不必往返 IAM。
 * 需要立即生效时清 Redis 里的 {@code iam:tok:*} 即可。
 */
@Component("perm")
public class PermissionChecker {

    private static final Logger log = LoggerFactory.getLogger(PermissionChecker.class);

    /** 内省器注入的 authority 前缀。见 {@code IamIntrospector#toAuthenticatedPrincipal}。 */
    private static final String PREFIX = "PERM_";

    public boolean has(String code) {
        return current().contains(PREFIX + code);
    }

    /** 任一即可。用于"被多个页面共用"的读接口——否则一个 403 会让整页空白。 */
    public boolean hasAny(String... codes) {
        Set<String> granted = current();
        for (String code : codes) {
            if (granted.contains(PREFIX + code)) {
                return true;
            }
        }
        return false;
    }

    /** 当前主体的全部权限码（不含前缀）。供接口返回"他能做什么"用。 */
    public Set<String> currentPermissions() {
        Set<String> out = new HashSet<>();
        for (String a : current()) {
            if (a.startsWith(PREFIX)) {
                out.add(a.substring(PREFIX.length()));
            }
        }
        return out;
    }

    private Set<String> current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getAuthorities() == null) {
            return Set.of();
        }
        Set<String> out = new HashSet<>(auth.getAuthorities().size());
        for (GrantedAuthority a : auth.getAuthorities()) {
            out.add(a.getAuthority());
        }
        return out;
    }
}
