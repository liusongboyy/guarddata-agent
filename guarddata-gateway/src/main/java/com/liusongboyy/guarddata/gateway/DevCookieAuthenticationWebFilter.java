package com.liusongboyy.guarddata.gateway;

import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * **仅 dev profile**：把 dev 登录的 Cookie 转成 SecurityContext 的认证态。
 *
 * <h2>为什么需要它，而不是只在 TokenRelayFilter 里读 Cookie</h2>
 *
 * <p>网关的安全链对 `/api/**` 要求 {@code authenticated()}。
 * 那一步在 GatewayFilter **之前**执行——没有认证态就直接 302 到登录页，
 * 请求根本到不了令牌中继。
 *
 * <p>症状是"dev 登录返回 302 成功、`/bff/me` 也说已登录，
 * 但每个 API 都跳回 /login"。而跳转看起来像会话丢了。
 *
 * <h2>为什么权限留空</h2>
 *
 * <p>这里只建立"有人登录了"这个事实。**功能权限在 service 里判**——
 * 与生产路径同一条判据（令牌内省回来的 {@code PERM_*}）。
 * 在这个过滤器里塞权限等于在网关开了第二个判定点。
 */
@Component
@Profile("dev")
/*
 * **必须排在 Spring Security 之前。**
 *
 * Security 的 WebFilterChainProxy 默认 order 是 -100。这个过滤器若用默认的
 * LOWEST_PRECEDENCE，会在安全链**之后**执行——而那时 302 已经发出去了。
 * 症状是"过滤器确实注册了，但 API 仍然跳登录"。
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class DevCookieAuthenticationWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpCookie cookie = exchange.getRequest().getCookies()
                .getFirst(DevLoginController.TOKEN_COOKIE);
        if (cookie == null || cookie.getValue() == null || cookie.getValue().isBlank()) {
            return chain.filter(exchange);
        }
        // 已经有认证态（OAuth2 会话）就不覆盖
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> chain.filter(exchange))
                .switchIfEmpty(chain.filter(exchange)
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                                new UsernamePasswordAuthenticationToken(
                                        "dev", null,
                                        AuthorityUtils.createAuthorityList("ROLE_USER")))));
    }
}
