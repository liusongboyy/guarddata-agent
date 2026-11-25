package com.liusongboyy.guarddata.gateway;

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
 * <h2>为什么不用 yml 里的 {@code - TokenRelay=}</h2>
 *
 * <p>内置的 TokenRelay 有自己的过期处理与失败策略，而这里要的是最小行为：
 * 会话里有令牌就注入，没有就放行让下游返回 401。
 *
 * <p>**也不能用 {@code DefaultReactiveOAuth2AuthorizedClientManager} 做自动刷新**：
 * 它需要完整的 {@code ClientRegistrationRepository}，而那个仓库在 IAM 不可达时
 * 可能建不出来，整个网关跟着起不来。这里的取舍是"令牌过期后重新登录"，
 * 换来的是"网关不因 IAM 暂时不可用而无法启动"。
 *
 * <h2>已带令牌的请求原样透传</h2>
 *
 * <p>脚本化验证与 CI 直接带 Bearer 打网关，那条路不该被改写。
 */
@Component
public class TokenRelayFilter implements GlobalFilter, Ordered {

    private static final String AUTH_HEADER = "Authorization";

    private final ServerOAuth2AuthorizedClientRepository authorizedClients;

    public TokenRelayFilter(ServerOAuth2AuthorizedClientRepository authorizedClients) {
        this.authorizedClients = authorizedClients;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(AUTH_HEADER);
        if (incoming != null && !incoming.isBlank()) {
            return chain.filter(exchange);
        }
        String path = exchange.getRequest().getPath().value();
        if (path.startsWith("/actuator/health")) {
            return chain.filter(exchange);
        }

        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> {
                    if (!(ctx.getAuthentication() instanceof OAuth2AuthenticationToken token)) {
                        // 未登录：放行，让下游按自己的规则返回 401。
                        // 在这里提前拒绝会让"静态资源"也被拦下
                        return chain.filter(exchange);
                    }
                    return authorizedClients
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
