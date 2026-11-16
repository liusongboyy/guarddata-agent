package com.liusongboyy.guarddata.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationEntryPoint;

/**
 * 网关的安全配置：BFF 模式的骨架。
 *
 * <h2>这里不做权限判定</h2>
 *
 * <p>网关只负责"这个人登录了没有"（会话存在与否）。
 * <b>功能权限与数据权限都在 service 里判</b>——多一个判定点就多一处
 * 可能不一致的地方，而那是最容易长出漏洞的地方。
 *
 * <h2>CSRF 在本层是开的</h2>
 *
 * <p>浏览器带着会话 Cookie 调网关，所以 CSRF 在本层成立（与 service 相反，
 * 那边是 Bearer 令牌，浏览器不会自动携带）。Cookie 名必须与 IAM 区分——
 * Cookie 不区分端口，同名会互相覆盖，表现为随机 403。
 */
@Configuration
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    @Bean
    public SecurityWebFilterChain gatewaySecurity(ServerHttpSecurity http) {
        http
                .authorizeExchange(ex -> ex
                        .pathMatchers("/actuator/health", "/login/**", "/oauth2/**", "/bff/callback")
                        .permitAll()
                        // 会话状态查询必须放行：未登录时它返回 401 **JSON**，
                        // 而前端要靠这个 JSON 判断"该显示登录页"。
                        // 若要求认证，用户拿到的是重定向而不是可读的响应
                        .pathMatchers("/bff/me").permitAll()
                        .anyExchange().authenticated())
                // 未登录的页面请求跳登录；API 请求返回 401
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        new RedirectServerAuthenticationEntryPoint("/login")))
                .oauth2Login(oauth -> {
                })
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
