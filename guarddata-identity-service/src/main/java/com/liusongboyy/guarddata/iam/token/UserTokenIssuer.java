package com.liusongboyy.guarddata.iam.token;

import com.liusongboyy.guarddata.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * 为**已认证的主体**签发一个不透明访问令牌。
 *
 * <h2>它不是"跳过校验的令牌作坊"</h2>
 *
 * <p>调用方必须先完成认证（{@code Authentication} 必须是已认证的），
 * 本类只负责"把这个主体变成一个可内省的令牌"。所以真实登录端点与
 * dev 端点都能用它，而密码校验各自负责——两条路径共用同一套签发逻辑，
 * 就不会出现"dev 能用的令牌，生产签不出来"这种分叉。
 *
 * <h2>为什么令牌格式必须是 REFERENCE</h2>
 *
 * <p>本项目用不透明令牌 + 内省（ADR-0004）：资源服务器（service）
 * 拿令牌去 IAM 换主体信息，而不是自己解析 JWT。
 * 若客户端配成 SELF_CONTAINED（JWT），内省端点对它就不可用，
 * 而 {@code IamIntrospector} 返回"令牌无效"——看起来像令牌过期。
 */
@Service
public class UserTokenIssuer {

    private static final Logger log = LoggerFactory.getLogger(UserTokenIssuer.class);

    /** BFF 客户端 id。它的 token settings 决定令牌格式与有效期。 */
    private static final String BFF_CLIENT_ID = "guarddata-web-bff";

    private final RegisteredClientRepository clients;
    private final OAuth2AuthorizationService authorizations;
    private final OAuth2TokenGenerator<?> tokenGenerator;
    private final AuthorizationServerSettings settings;

    public UserTokenIssuer(RegisteredClientRepository clients,
                           OAuth2AuthorizationService authorizations,
                           OAuth2TokenGenerator<?> tokenGenerator,
                           AuthorizationServerSettings settings) {
        this.clients = clients;
        this.authorizations = authorizations;
        this.tokenGenerator = tokenGenerator;
        this.settings = settings;
    }

    /**
     * 签发。
     *
     * @param auth **必须已认证**。未认证时抛异常而不是签发一个匿名令牌
     * @return 令牌字符串
     */
    public String issue(Authentication auth) {
        if (auth == null || !auth.isAuthenticated()) {
            throw new BusinessException(40100, "未认证的主体不能签发令牌");
        }
        RegisteredClient client = clients.findByClientId(BFF_CLIENT_ID);
        if (client == null) {
            throw new BusinessException(50000, "BFF 客户端未注册，无法签发令牌");
        }

        // Security 7 起 OAuth2TokenContext 是接口，构建器在 DefaultOAuth2TokenContext 上。
        // 用接口名调 .builder() 编译不过，而报错只说"找不到符号方法 builder()"
        DefaultOAuth2TokenContext context = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .principal(auth)
                // 令牌生成器要求它非空（否则抛 "authorizationServerContext cannot be null"）。
                // 正常流程里由授权服务器的过滤器放进 ThreadLocal，而登录端点
                // **在授权服务器的过滤链之外**——所以必须自己构造一个传进去
                .authorizationServerContext(serverContext())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(client.getScopes())
                // 注意不是 OAuth2AccessToken.TokenType.BEARER：
                // 这里的 tokenType 是"要签发哪种令牌"，不是 HTTP 认证方案
                .tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .build();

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

        log.info("已为 {} 签发访问令牌", auth.getName());
        return accessToken.getTokenValue();
    }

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

    /**
     * 把令牌写进 authorization，**键必须是 {@code OAuth2AccessToken.class}**。
     *
     * <p>从 chatdata 抄来的隐蔽坑：
     * {@code OAuth2Authorization.Builder#token(T)} 以 {@code token.getClass()} 为键，
     * 而生产生成器返回的是内部子类（{@code OAuth2AccessTokenClaims}）。
     * 原样放进去，键就成了那个子类，{@code JdbcOAuth2AuthorizationService}
     * 按 {@code OAuth2AccessToken.class} 取不到——<b>落库时
     * {@code access_token_value} 全为 NULL</b>。
     *
     * <p>症状是：签发返回 200 且带回 token 字符串，但拿它调任何资源服务器
     * 都是 401，而 IAM 日志里没有任何异常。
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
}
