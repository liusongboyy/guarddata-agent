package com.liusongboyy.guarddata.iam.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * 业务过滤链。
 *
 * <h2>登录是 JSON 接口，不是表单登录</h2>
 *
 * <p>IAM 前端是独立的 Vue 应用。因此这里**不配 formLogin**：
 * 未认证的浏览器请求返回 401（前端自己跳登录路由），
 * 登录由 {@code POST /iam/auth/login} 完成。
 *
 * <p>唯一的例外是 {@code /login}（授权码流程里浏览器被重定向到的那一页）——
 * 那一页也由前端提供，所以它同样放行。
 *
 * <h2>CSRF Cookie 名必须与网关区分</h2>
 *
 * <p>Cookie 不区分端口，两层的 XSRF-TOKEN 同名会互相覆盖，
 * 结果是**随机 403**——而随机性会让它看起来像并发问题。
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 会话里的 SecurityContext 仓库。
     *
     * <p>显式声明成 Bean：登录接口与过滤链必须用**同一个**仓库，
     * 否则接口写进去的上下文，过滤链读不到——表现为"登录成功但下一个请求仍是未登录"。
     */
    @Bean
    public SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration)
            throws Exception {
        return configuration.getAuthenticationManager();
    }

    private static CookieCsrfTokenRepository iamCsrfRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName("GUARD_IAM_XSRF");
        repository.setHeaderName("X-XSRF-TOKEN");
        return repository;
    }

    @Bean
    public SecurityFilterChain defaultSecurityFilterChain(
            HttpSecurity http,
            SecurityContextRepository securityContextRepository,
            IamProperties properties) throws Exception {

        // 功能权限关闭时退回粗粒度判据。这是回滚闸：没有它，
        // 一旦这套判定出问题就只能改代码才能退回去
        boolean fineGrained = properties.getFunctionalPermissions().isEnabled();

        // SPA 读 Cookie 里的 CSRF token 再回填请求头；不用 Xor 处理器，
        // 否则前端拿到的 token 与后端校验的不是同一个
        CsrfTokenRequestAttributeHandler csrfHandler = new CsrfTokenRequestAttributeHandler();
        csrfHandler.setCsrfRequestAttributeName(null);

        http
                .securityMatcher("/**")
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(
                                    "/login",
                                    "/iam/app/**",
                                    "/iam/auth/login",
                                    "/iam/auth/csrf",
                                    // dev 令牌端点（仅 dev profile 存在）。
                                    // 不在这里放行的话，未登录的 curl 会被 401 挡掉，
                                    // 而它本来就是为了"在登录之前拿到令牌"——
                                    // 症状是"密码明明对，却永远拿不到令牌"
                                    "/iam/dev/**",
                                    // 令牌换主体：凭据是令牌本身（Bearer），不是会话
                                    "/iam/principal",
                                    "/oauth2/**",
                                    "/.well-known/**",
                                    "/error",
                                    "/actuator/health")
                            .permitAll();

                    // 管理面。细粒度判定在**每个控制器方法的 @PreAuthorize 上**
                    // （类级默认为拒绝），这里只要求"已登录"——
                    // 否则只有某一项权限的人进不来。
                    if (fineGrained) {
                        auth.requestMatchers("/iam/admin/**").authenticated();
                    } else {
                        auth.requestMatchers("/iam/admin/**").hasRole("super_admin");
                    }
                    auth.anyRequest().authenticated();
                })
                .csrf(csrf -> csrf
                        .csrfTokenRepository(iamCsrfRepository())
                        .csrfTokenRequestHandler(csrfHandler)
                        // dev 令牌端点只给 curl 用，拿不到 CSRF cookie。
                        // **它只在 dev profile 存在**（@Profile("dev")），
                        // 所以这条豁免在生产上指向一个不存在的路径——
                        // 但仍然是"关掉一段 CSRF 保护"这件事，必须写在这里
                        // 让人一眼看见，而不是藏在别处
                        .ignoringRequestMatchers("/iam/dev/**"))
                .securityContext(context -> context
                        .securityContextRepository(securityContextRepository))
                .logout(logout -> logout
                        // Security 7 移除了 AntPathRequestMatcher，改用 PathPatternRequestMatcher
                        .logoutRequestMatcher(
                                PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/iam/auth/logout"))
                        .invalidateHttpSession(true)
                        .deleteCookies("GUARD_IAM_SESSION")
                        .logoutSuccessHandler((request, response, authentication) ->
                                response.setStatus(HttpStatus.NO_CONTENT.value())))
                // 未认证返回 401，让前端自己决定跳登录页；不在这里重定向
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));

        return http.build();
    }
}
