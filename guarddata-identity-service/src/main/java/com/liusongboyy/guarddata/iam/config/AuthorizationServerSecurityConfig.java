package com.liusongboyy.guarddata.iam.config;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;

/**
 * 授权服务器的过滤链。
 *
 * <h2>顺序必须在默认链之前</h2>
 *
 * <p>它用 {@code getEndpointsMatcher()} 精确匹配 {@code /oauth2/**} 与
 * {@code /.well-known/**}，其余请求交给默认链。放错顺序的表现是
 * "授权码流程永远拿不到令牌"，而登录页看起来完全正常。
 *
 * <h2>Security 7 的 API 变更（踩过的两个坑）</h2>
 *
 * <ol>
 *   <li><b>包路径变了。</b>configurer 现在是
 *       {@code org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization}，
 *       不再是 {@code ...oauth2.server.authorization.config.annotation.web.configurers}。
 *       而且 {@code OAuth2AuthorizationServerConfiguration} 这个工具类换成了
 *       "直接 new configurer + 用 {@code http.with(...)} 挂上去"。</li>
 *   <li><b>配置必须在 {@code with(...)} 的回调里做。</b>configurer 挂到 HttpSecurity
 *       之前 {@code getBuilder()} 为 null，先调 setter 会抛
 *       "securityBuilder cannot be null"——而报错指向那一行 setter，看不出是顺序问题。</li>
 * </ol>
 *
 * <h2>未认证时的两种行为</h2>
 *
 * <p>浏览器（Accept: text/html）被重定向到 {@code /login}；API 客户端拿到 401。
 * 不分流的话，curl 调令牌端点会被重定向到一个 HTML 页面，
 * 而那个响应体里的错误信息毫无用处。
 */
@Configuration
public class AuthorizationServerSecurityConfig {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public SecurityFilterChain authorizationServerSecurityFilterChain(
            HttpSecurity http,
            RegisteredClientRepository clients,
            OAuth2AuthorizationService authorizations,
            OAuth2AuthorizationConsentService consents,
            AuthorizationServerSettings settings,
            OAuth2TokenGenerator<?> tokenGenerator,
            SecurityContextRepository securityContextRepository) throws Exception {

        OAuth2AuthorizationServerConfigurer configurer = new OAuth2AuthorizationServerConfigurer();

        http
                .securityMatcher(configurer.getEndpointsMatcher())
                .with(configurer, c -> c
                        .registeredClientRepository(clients)
                        .authorizationService(authorizations)
                        .authorizationConsentService(consents)
                        .authorizationServerSettings(settings)
                        // .tokenGenerator(...) 之前的 OIDC：
                        // **不调用 .oidc(...)**。Security 7 里 OIDC 默认不启用，
                        // 而 OidcConfigurer 没有 disable()——想"显式关掉"反而编译不过。
                        // 要开启须先让 jwkSource 可持久化并支持 kid 轮换，
                        // 否则多实例部署时 A 实例签的 id_token 在 B 实例验不过
                        .tokenGenerator(tokenGenerator))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .securityContext(context -> context
                        .securityContextRepository(securityContextRepository))
                // 令牌端点的调用方用客户端凭证认证，不用 CSRF token
                .csrf(csrf -> csrf.ignoringRequestMatchers(configurer.getEndpointsMatcher()))
                .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint("/login"),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));

        return http.build();
    }

    @Bean
    public JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwkSource) {
        return new NimbusJwtEncoder(jwkSource);
    }

    /**
     * 令牌生成器。
     *
     * <p>访问令牌走哪个生成器**由客户端的 tokenSettings 决定**：
     * 本项目所有客户端都是 {@code OAuth2TokenFormat.REFERENCE}，
     * 因此实际签发的是不透明引用令牌；{@link JwtGenerator} 只是备着。
     *
     * <p>缺这个 bean 时授权服务器启动失败，报的是"找不到 OAuth2TokenGenerator"——
     * 而它看起来像是个可选组件，实际上不是。
     */
    @Bean
    public OAuth2TokenGenerator<?> tokenGenerator(JwtEncoder jwtEncoder) {
        return new DelegatingOAuth2TokenGenerator(
                new JwtGenerator(jwtEncoder),
                new OAuth2AccessTokenGenerator(),
                new OAuth2RefreshTokenGenerator());
    }
}
