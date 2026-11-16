package com.liusongboyy.guarddata.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * BFF 的核心：把会话里的令牌转成下游请求的 `Authorization` 头。
 *
 * <h2>没有它，整个链路是断的</h2>
 *
 * <p>网关是唯一入口，浏览器只有会话 Cookie。下游 service 不认 Cookie，
 * 只认 Bearer 令牌。所以网关必须在转发时**替用户带上令牌**。
 *
 * <p>缺了它的症状很有欺骗性：网关 200、路由正常、请求确实到了 service，
 * 但每个 API 都是 401。而 401 看起来像"没登录"，让人去查会话配置。
 *
 * <h2>两种令牌来源</h2>
 *
 * <ol>
 *   <li><b>dev 一键登录</b>：{@code DevLoginController} 把令牌放进会话属性。
 *       仅 dev profile 下存在</li>
 *   <li><b>OAuth2 授权码</b>：令牌在 {@link OAuth2AuthorizedClient} 里，
 *       由 Spring Security 管理（含过期与刷新）</li>
 * </ol>
 *
 * <h2>为什么不用 DefaultReactiveOAuth2AuthorizedClientManager</h2>
 *
 * <p>它能在令牌过期时自动刷新，但构造它需要 {@code ClientRegistrationRepository}——
 * 而这个仓库只在配了完整的 {@code spring.security.oauth2.client.provider}
 * 时才存在。BFF 的 isser 发现地址在 IAM 未启动时会拉不到，
 * 于是仓库为 null，管理器构造直接抛异常，**整个网关起不来**。
 *
 * <p>所以这里直接读会话里的 authorized client。代价是令牌过期后
 * 需要重新登录（而不是自动刷新），而收益是**网关不因 IAM 暂时不可用而无法启动**。
 * 对 M4 的端到端演示，这个取舍是对的；真正要自动刷新时应显式配置
 * {@code ClientRegistrationRepository} 后再注入管理器。
 */
@Component
public class TokenRelayFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(TokenRelayFilter.class);
    private static final String AUTH_HEADER = "Authorization";

    private final ServerOAuth2AuthorizedClientRepository authorizedClientRepository;

    public TokenRelayFilter(ServerOAuth2AuthorizedClientRepository authorizedClientRepository) {
        this.authorizedClientRepository = authorizedClientRepository;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 已带令牌的请求（脚本化验证、CI）：原样透传
        String incoming = exchange.getRequest().getHeaders().getFirst(AUTH_HEADER);
        if (incoming != null && !incoming.isBlank()) {
            return chain.filter(exchange);
        }
        String path = exchange.getRequest().getPath().value();
        if (path.startsWith("/actuator/health")) {
            return chain.filter(exchange);
        }

        // dev 登录把令牌放在 HttpOnly Cookie 里（见 DevLoginController）。
        // 它优先于 OAuth2 会话：dev 环境里没有走授权码流程
        var cookie = exchange.getRequest().getCookies()
                .getFirst(DevLoginController.TOKEN_COOKIE);
        if (cookie != null && cookie.getValue() != null && !cookie.getValue().isBlank()) {
            return chain.filter(withBearer(exchange, cookie.getValue()));
        }

        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> {
                    if (!(ctx.getAuthentication() instanceof OAuth2AuthenticationToken token)) {
                        return chain.filter(exchange);
                    }
                    return authorizedClientRepository
                            .loadAuthorizedClient(
                                    token.getAuthorizedClientRegistrationId(),
                                    ctx.getAuthentication(), exchange)
                            .flatMap(client -> chain.filter(
                                    withBearer(exchange, client.getAccessToken().getTokenValue())))
                            .switchIfEmpty(chain.filter(exchange));
                })
                .switchIfEmpty(chain.filter(exchange));
    }

    private ServerWebExchange withBearer(ServerWebExchange exchange, String tokenValue) {
        return exchange.mutate()
                .request(r -> r.headers(h -> h.put(AUTH_HEADER, List.of("Bearer " + tokenValue))))
                .build();
    }

    /**
     * 排在最前：令牌必须在路由转发**之前**注入。
     *
     * <p>顺序错了的症状是"头没带上"，而网关日志里看不出任何异常。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
