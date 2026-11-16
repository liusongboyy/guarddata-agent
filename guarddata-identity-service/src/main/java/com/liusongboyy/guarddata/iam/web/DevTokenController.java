package com.liusongboyy.guarddata.iam.web;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 开发期直接发一个用户令牌。**只在 {@code dev} profile 生效。**
 *
 * <h2>为什么需要它</h2>
 *
 * <p>生产上拿用户令牌只有一条合法路径：浏览器走授权码 + PKCE。
 * 那条路径需要前端与回调地址，用 curl 复现不了——于是端到端验证
 * （"带用户身份的令牌能不能被 service 认可、权限判得对不对"）
 * 在开发期就做不了，而那恰恰是 M0 最需要验证的东西。
 *
 * <h2>为什么用 {@code @Profile("dev")} 而不是"配一个开关"</h2>
 *
 * <p>配置开关会漏。一个 {@code dev-token.enabled=false} 写在某个
 * profile 的 yml 里，换一个环境就没人记得检查。而 {@code @Profile}
 * 让这个类**在非 dev 环境里根本不存在**——不是"关掉了"，是没有这个 Bean。
 *
 * <h2>它绕过的东西</h2>
 *
 * <p>它跳过授权码流程与 PKCE，直接用已经过认证的主体签发令牌。
 * 换句话说：<b>拿到这个端点的访问权就等于能拿到任意已有用户的令牌</b>。
 * 所以它必须是 dev-only，且日志里要说清楚这件事。
 */
@RestController
@RequestMapping("/iam/dev")
@Profile("dev")
public class DevTokenController {

    private static final Logger log = LoggerFactory.getLogger(DevTokenController.class);

    private final AuthenticationManager authenticationManager;
    private final RegisteredClientRepository clients;
    private final OAuth2AuthorizationService authorizations;
    private final OAuth2TokenGenerator<?> tokenGenerator;
    private final AuthorizationServerSettings settings;

    public DevTokenController(AuthenticationManager authenticationManager,
                              RegisteredClientRepository clients,
                              OAuth2AuthorizationService authorizations,
                              OAuth2TokenGenerator<?> tokenGenerator,
                              AuthorizationServerSettings settings) {
        this.authenticationManager = authenticationManager;
        this.clients = clients;
        this.authorizations = authorizations;
        this.tokenGenerator = tokenGenerator;
        this.settings = settings;
    }

    /**
     * 授权服务器上下文。
     *
     * <p>正常流程里它由授权服务器的过滤器放进 ThreadLocal，而本端点
     * **在那条过滤链之外**——{@code AuthorizationServerContextHolder.getContext()}
     * 是空的，直接拿来用会抛 {@code value cannot be null}。
     *
     * <p>所以这里手工构造一个最小实现：令牌生成器只需要 issuer。
     */
    private AuthorizationServerContext serverContext() {
        return new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return settings.getIssuer();
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return settings;
            }
        };
    }

    public record Body(String username, String password) {
    }

    /**
     * 把令牌写进 authorization，**键必须是 {@code OAuth2AccessToken.class}**。
     *
     * <p>这是个极其隐蔽的坑，照抄 chatdata 的结论：
     * {@code OAuth2Authorization.Builder#token(T)} 以 {@code token.getClass()} 为键，
     * 而生产生成器返回的是内部子类（{@code OAuth2AccessTokenClaims}）。
     * 原样放进去，键就成了那个子类，{@code JdbcOAuth2AuthorizationService}
     * 按 {@code OAuth2AccessToken.class} 取不到——<b>落库时
     * {@code access_token_value} 全为 NULL</b>。
     *
     * <p>症状是：换令牌返回 200 且带回 token 字符串，但拿它调任何资源服务器
     * 都是 401，而 IAM 日志里没有任何异常。我第一次遇到时花了很久，
     * 因为"令牌签发成功"与"令牌不可用"看起来是矛盾的。
     *
     * <p>所以这里重建一个 {@code OAuth2AccessToken}（让键正确），
     * 并把子类的 claims 作为元数据带上（不丢生成器写入的声明）。
     */
    private static void registerAccessToken(OAuth2Authorization.Builder builder,
                                            OAuth2AccessToken generated,
                                            OAuth2TokenContext context) {
        OAuth2AccessToken token = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER,
                generated.getTokenValue(),
                generated.getIssuedAt(),
                generated.getExpiresAt(),
                context.getAuthorizedScopes());

        builder.token(token, metadata -> {
            if (generated instanceof ClaimAccessor claims) {
                metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims.getClaims());
            }
            metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, false);
            metadata.put(OAuth2TokenFormat.class.getName(),
                    context.getRegisteredClient().getTokenSettings()
                            .getAccessTokenFormat().getValue());
        });
    }

    /**
     * 用账号密码换一个 access token。
     *
     * <p>走的是与真实登录**同一套** AuthenticationManager——
     * 不是"跳过校验直接发令牌"。所以密码错了照样 401。
     */
    @PostMapping("/token")
    public ResponseEntity<?> token(@RequestBody Body body) {
        Authentication auth;
        try {
            auth = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(
                            body.username(), body.password()));
        } catch (RuntimeException e) {
            return ResponseEntity.status(401).body(Map.of("message", "用户名或密码错误"));
        }

        RegisteredClient client = clients.findByClientId("guarddata-web-bff");
        if (client == null) {
            throw new BusinessException(50000, "BFF 客户端未注册，无法签发开发令牌");
        }

        // Security 7 起 OAuth2TokenContext 是接口，构建器在 DefaultOAuth2TokenContext 上。
        // 用接口名调 .builder() 编译不过，而报错只说"找不到符号方法 builder()"，
        // 不会提示"该类已改为接口"
        DefaultOAuth2TokenContext context = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .principal(auth)
                // 令牌生成器要求它非空（否则抛 "authorizationServerContext cannot be null"）。
                // 正常流程里由授权服务器的过滤器放进 ThreadLocal，而本端点
                // **在授权服务器的过滤链之外**——所以必须自己取出来传进去。
                // 这是这个端点唯一的坑：不传的话报错信息只说"不能为 null"，
                // 不会提示"你在过滤链外面"
                .authorizationServerContext(serverContext())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(client.getScopes())
                // 注意不是 OAuth2AccessToken.TokenType.BEARER：
                // 这里的 tokenType 是"要签发哪种令牌"（ACCESS_TOKEN / REFRESH_TOKEN …），
                // 不是 HTTP 认证方案。两者同名但完全不是一回事
                .tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .build();

        // Security 7 起 generate 直接返回 OAuth2Token（不再包一层 getToken()）
        OAuth2Token generated = tokenGenerator.generate(context);
        if (!(generated instanceof OAuth2AccessToken accessToken)) {
            throw new BusinessException(50000, "令牌生成失败（客户端必须是 REFERENCE 模式）");
        }

        OAuth2Authorization.Builder builder = OAuth2Authorization.withRegisteredClient(client)
                .id(UUID.randomUUID().toString())
                .principalName(auth.getName())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(client.getScopes());
        registerAccessToken(builder, accessToken, context);
        authorizations.save(builder.build());

        log.warn("【dev】已为 {} 签发开发令牌。这个端点在生产不存在", auth.getName());
        return ResponseEntity.ok(Map.of(
                "access_token", accessToken.getTokenValue(),
                "token_type", "Bearer",
                "expires_in", Math.max(0,
                        accessToken.getExpiresAt().getEpochSecond() - Instant.now().getEpochSecond())));
    }
}
