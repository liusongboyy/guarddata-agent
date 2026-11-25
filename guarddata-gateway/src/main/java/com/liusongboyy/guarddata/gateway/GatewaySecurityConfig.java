package com.liusongboyy.guarddata.gateway;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.server.DefaultServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authentication.HttpStatusServerEntryPoint;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationSuccessHandler;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.csrf.CookieServerCsrfTokenRepository;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.server.savedrequest.WebSessionServerRequestCache;
import org.springframework.security.web.server.util.matcher.PathPatternParserServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/**
 * 网关的安全配置（reactive）。
 *
 * <h2>它做 BFF，不做资源服务器</h2>
 *
 * <p>浏览器只拿会话 Cookie；令牌存在网关的会话里（Redis），由 {@code TokenRelay}
 * 过滤器注入上游。**网关自己不校验业务权限**——那是 IAM 与 service 的事：
 * 多一个判定点就多一处可能不一致的地方，而那是最容易长出漏洞的地方。
 *
 * <h2>登录走 IAM 的授权码 + PKCE</h2>
 *
 * <p>本应用**没有登录表单**。未登录的页面请求被 302 到
 * {@code /oauth2/authorization/iam}，IAM 那边自己渲染登录页（账号密码只经过 IAM）。
 * 登录成功后带着授权码回到 {@code /bff/callback}，网关换到不透明令牌并放进会话。
 *
 * <p>机器码/脚本没有浏览器，无法走这条路——那正是真实登录应有的样子。
 * 联调需要令牌时用 IAM 自己的服务客户端换 client_credentials，不走本网关。
 *
 * <h2>为什么端点写字面量，四段全写</h2>
 *
 * <p>在 {@code application.yml} 里用 {@code issuer-uri} 会让 Spring 启动时去拉
 * discovery 文档；IAM 未起来时那一步失败，{@code ClientRegistrationRepository}
 * 直接变 null，网关跟着起不来。IV 个端点写字面量则没有启动期依赖。
 */
@Configuration
@EnableWebFluxSecurity
public class GatewaySecurityConfig {

    /** 客户端注册 id，与 {@code application.yml} 里 {@code registration.iam} 一致。 */
    static final String CLIENT_REGISTRATION_ID = "iam";

    @Bean
    public SecurityWebFilterChain gatewaySecurity(
            ServerHttpSecurity http,
            ServerOAuth2AuthorizationRequestResolver authorizationRequestResolver) {
        return http
                .authorizeExchange(ex -> ex
                        .pathMatchers("/actuator/health").permitAll()
                        // 根路径只是跳到 /app/，放行免得未登录时多绕一次 IAM
                        .pathMatchers("/").permitAll()
                        // 转发给 IAM 的路径：下游自己鉴权（IAM 的登录与授权端点）
                        .pathMatchers("/iam/**", "/oauth2/**", "/.well-known/**",
                                "/login", "/captcha/**").permitAll()
                        // **整个前端都必须放行。**
                        //
                        // 不放行的表现是**登录页自己也进不去**：未登录 → 302 到
                        // /oauth2/authorization/iam → IAM 登录 → 回 /app/incidents →
                        // 若 /app/** 要求认证而会话又刚建立，就会在两个重定向之间打转，
                        // 浏览器最后停在一个空白页上。
                        //
                        // 前端产物没有秘密（源码都在浏览器里）；真正的保护在
                        // /api/** 上——每个数据请求仍要令牌。这也与 service 侧一致。
                        .pathMatchers("/app/**", "/app").permitAll()
                        // BFF 自己的端点：登录入口与回调必须放行，主体查询要求已登录
                        .pathMatchers("/bff/login", "/bff/callback").permitAll()
                        .pathMatchers("/bff/me").authenticated()
                        // 业务接口：必须已登录。令牌由 TokenRelay 注入，service 自己内省校验
                        .pathMatchers("/api/**").authenticated()
                        .anyExchange().authenticated())
                .oauth2Login(oauth -> oauth
                        // WebFlux 的 oauth2Login 没有 redirectionEndpoint()，回调路径靠 matcher 指定。
                        // 它必须与注册的 redirect_uri 一致，否则登录过滤器不认这个回调
                        .authenticationMatcher(ServerWebExchangeMatchers.pathMatchers(
                                HttpMethod.GET, "/bff/callback"))
                        .authorizationRequestResolver(authorizationRequestResolver)
                        // 带 request cache：深链接（如 /app/incidents）登录后回到原处
                        .authenticationSuccessHandler(successHandler()))
                .logout(logout -> logout
                        .logoutUrl("/bff/logout")
                        .logoutSuccessHandler((exchange, authentication) -> {
                            var response = exchange.getExchange().getResponse();
                            response.setStatusCode(HttpStatus.NO_CONTENT);
                            return response.setComplete();
                        }))
                // 会话 Cookie 鉴权必须防 CSRF：Cookie 给非 HttpOnly 的 XSRF-TOKEN，
                // 前端回填到 X-XSRF-TOKEN 头
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieServerCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler())
                        // IAM 有自己的会话与 CSRF 防护（Cookie 名也改成了 IAM-XSRF-TOKEN），
                        // 这里再拦一次既多余又必然冲突：同一个 X-XSRF-TOKEN 头
                        // 只能放一个 token
                        .requireCsrfProtectionMatcher(GatewaySecurityConfig::requireCsrf))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(entryPoint()))
                .build();
    }

    /**
     * 未认证时的分流。
     *
     * <p><strong>{@code /api/**} 与 {@code /bff/me} 返回 401，页面导航才重定向。</strong>
     * 默认入口点一律 302 到授权端点——fetch 跟着 302 走会拿到一页 HTML，
     * 前端只能看到"解析失败"，而真实原因是"未登录"。
     *
     * <p>{@code /bff/me} 必须在返回 401 的这一侧：它是前端判断
     * "会话还活着吗"的唯一依据（见 {@code useSession.checkSession}）。
     * 让它 302 的话，浏览器会自动跟到 IAM——于是"检查会话"这个动作
     * 变成了一次登录尝试，而返回的 HTML 让前端解析失败，最终表现为
     * "每次点页面都跳一次登录页"。
     *
     * <p>Security 7 的 reactive {@code ExceptionHandlingSpec} 没有
     * {@code defaultAuthenticationEntryPointFor}，所以这里自己做匹配分流。
     */
    private static ServerAuthenticationEntryPoint entryPoint() {
        PathPatternParserServerWebExchangeMatcher api =
                new PathPatternParserServerWebExchangeMatcher("/api/**");
        PathPatternParserServerWebExchangeMatcher me =
                new PathPatternParserServerWebExchangeMatcher("/bff/me");
        ServerAuthenticationEntryPoint unauthorized =
                new HttpStatusServerEntryPoint(HttpStatus.UNAUTHORIZED);
        ServerAuthenticationEntryPoint login =
                new RedirectServerAuthenticationEntryPoint("/oauth2/authorization/iam");

        // 注意：不能写 flatMap(...).switchIfEmpty(login...)。
        // commence 返回 Mono<Void>，**完成时是空的**，switchIfEmpty 会把它当成
        // "没匹配上"，于是又跑一遍登录重定向，把刚写好的 401 覆盖成 302（实测踩过）。
        // 先归一成一个布尔再分支，语义才与意图一致。
        return (exchange, e) -> api.matches(exchange)
                .flatMap(apiMatch -> apiMatch.isMatch()
                        ? Mono.just(Boolean.TRUE)
                        : me.matches(exchange).map(ServerWebExchangeMatcher.MatchResult::isMatch))
                .defaultIfEmpty(Boolean.FALSE)
                .flatMap(isApi -> Boolean.TRUE.equals(isApi)
                        ? unauthorized.commence(exchange, e)
                        : login.commence(exchange, e));
    }

    /**
     * 需要网关校验 CSRF 的请求：非安全方法，且目标不是 IAM / 授权服务器。
     */
    private static Mono<ServerWebExchangeMatcher.MatchResult> requireCsrf(
            org.springframework.web.server.ServerWebExchange exchange) {
        String method = exchange.getRequest().getMethod().name();
        boolean safe = "GET".equals(method) || "HEAD".equals(method)
                || "TRACE".equals(method) || "OPTIONS".equals(method);
        String path = exchange.getRequest().getPath().value();
        boolean handledByIam = path.startsWith("/iam/") || path.startsWith("/oauth2/");
        return safe || handledByIam
                ? ServerWebExchangeMatcher.MatchResult.notMatch()
                : ServerWebExchangeMatcher.MatchResult.match();
    }

    private static RedirectServerAuthenticationSuccessHandler successHandler() {
        RedirectServerAuthenticationSuccessHandler handler =
                new RedirectServerAuthenticationSuccessHandler("/app/");
        handler.setRequestCache(new WebSessionServerRequestCache());
        return handler;
    }

    /**
     * 让 CSRF Cookie 在**第一个 GET** 上就下发。
     *
     * <p>Spring Security 的 CSRF token 是惰性的：没人读它就没人写 Cookie，
     * 于是 SPA 的第一次写请求会因为"读不到 XSRF-TOKEN"而 403。
     * 这个过滤器订阅一次 token，把 Cookie 触发出来。
     */
    @Bean
    public WebFilter csrfCookieWebFilter() {
        return (exchange, chain) -> exchange
                .getAttributeOrDefault(CsrfToken.class.getName(), Mono.empty())
                .then(chain.filter(exchange));
    }

    /**
     * 授权请求解析器，**强制带 PKCE**。
     *
     * <p>Spring Security 只对公共客户端自动加 PKCE，而 BFF 是机密客户端；
     * IAM 注册时设了 {@code requireProofKey(true)}，不带 {@code code_challenge}
     * 会被授权端点以 invalid_request 拒绝。
     */
    @Bean
    public ServerOAuth2AuthorizationRequestResolver authorizationRequestResolver(
            ReactiveClientRegistrationRepository clientRegistrationRepository) {
        DefaultServerOAuth2AuthorizationRequestResolver resolver =
                new DefaultServerOAuth2AuthorizationRequestResolver(clientRegistrationRepository);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return resolver;
    }
}
