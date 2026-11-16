package com.liusongboyy.guarddata.service.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import com.liusongboyy.guarddata.iam.client.IamIntrospector;

/**
 * 资源服务器的安全配置。
 *
 * <h2>无状态：{@code STATELESS}</h2>
 *
 * <p>service 不接受浏览器直连，只接受带 Bearer 令牌的请求（浏览器走网关 BFF）。
 * 所以它不需要会话——建会话会让多实例的负载均衡变成"要粘性会话"，
 * 而那是可以避免的复杂度。
 *
 * <h2>CSRF 关闭的理由</h2>
 *
 * <p>CSRF 攻击依赖浏览器自动携带凭据（Cookie）。这里凭据是
 * {@code Authorization: Bearer} 头——浏览器不会自动带它，
 * 所以 CSRF 在本服务上不成立。**这不是"图省事"**：
 * 如果哪天这里改成接受 Cookie，就必须把 CSRF 打开。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain apiSecurity(HttpSecurity http,
                                           IamIntrospector iamIntrospector) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/error").permitAll()
                        // 前端静态资源必须放行。
                        //
                        // **不放行的症状不是 401 而是白屏**：浏览器先请求 /app/，
                        // 拿到 401 就不会再去取 assets，控制台只有一个失败的文档请求。
                        // 而静态资源本身没有秘密（源码都在浏览器里），
                        // 真正的保护在 /api/** 上——每个数据请求仍要求 Bearer 令牌。
                        //
                        // 这也与网关的分工一致：网关判"登录了没有"，
                        // service 判"能做什么"。静态资源不需要后者。
                        .requestMatchers("/app/**", "/app").permitAll()
                        // 其余一律要求认证。具体的功能权限由各方法上的
                        // @PreAuthorize 判——这里只保证"至少是已登录的人"
                        .anyRequest().authenticated())
                // 显式指定内省器：不用自动装配的那个（它走标准 /oauth2/introspect，
                // 拿不到角色与组织）
                .oauth2ResourceServer(rs ->
                        rs.opaqueToken(opaque -> opaque.introspector(iamIntrospector)))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable());
        return http.build();
    }
}
