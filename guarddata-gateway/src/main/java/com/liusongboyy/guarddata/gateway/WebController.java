package com.liusongboyy.guarddata.gateway;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BFF 的三个端点：登录入口、当前主体、令牌就绪状态。
 *
 * <h2>{@code /bff/me} 为什么不转发到 service</h2>
 *
 * <p>它回答的是"这个浏览器的会话还活着吗"，答案在网关。
 * 转发到 service 会得到永远 401（service 不看 Cookie），
 * 而前端据此会以为用户没登录。
 *
 * <h2>令牌不回显</h2>
 *
 * <p>只报"有没有、什么时候到期"，排查"为什么 401"时这两条够用，
 * 而令牌本身不该出现在响应或日志里。
 *
 * <h2>角色与权限谁说了算</h2>
 *
 * <p>这里回显的是<b>登录那一刻</b>抓到的属性。要判断"界面该显示哪些按钮"，
 * 前端该问 service 的 {@code /api/guard/me}——它读的是令牌内省结果
 * （30 秒缓存），与 {@code @PreAuthorize} 同源。
 *
 * <p>用这里的属性去判权限，会出现"管理员改完权限、用户不重新登录就看不到变化"，
 * 而点旧按钮又 403。
 */
@RestController
public class WebController {

    private final ServerOAuth2AuthorizedClientRepository authorizedClients;

    public WebController(ServerOAuth2AuthorizedClientRepository authorizedClients) {
        this.authorizedClients = authorizedClients;
    }

    /**
     * 根路径 → 管理台。
     *
     * <h2>为什么必须有这一条</h2>
     *
     * <p>网关只转发 {@code /app/**} 与 {@code /api/**}，{@code /} 不匹配任何路由——
     * 而服务的 SPA 回退也只处理 {@code /app/…}。所以直接访问根路径时：
     * 未登录会被安全链 302 到 IAM，**登录回来再访问 {@code /} 就是 404**。
     *
     * <p>那个 404 特别难判断：用户刚登录成功，看到的却是一个错误页，
     * 第一反应是"登录坏了"。实测踩到过。
     *
     * <p>放行（permitAll）而不是要求登录：重定向本身不泄露任何信息，
     * 而要求登录会让未认证时多绕一次 IAM 往返。
     */
    @GetMapping("/")
    public Mono<Void> root(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(java.net.URI.create("/app/"));
        return exchange.getResponse().setComplete();
    }

    /** 登录入口：交给 Spring Security 的授权码流程（带 PKCE）。 */
    @GetMapping("/bff/login")
    public Mono<Void> login(ServerWebExchange exchange) {
        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders()
                .setLocation(java.net.URI.create("/oauth2/authorization/" + GatewaySecurityConfig.CLIENT_REGISTRATION_ID));
        return exchange.getResponse().setComplete();
    }

    @GetMapping("/bff/me")
    public Mono<ResponseEntity<Map<String, Object>>> me(Authentication authentication,
                                                       ServerWebExchange exchange) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OAuth2User user)) {
            // 401 **JSON**而不是异常：前端靠这个 JSON 判断该显示登录页
            return Mono.just(ResponseEntity.status(401)
                    .body(Map.of("authenticated", false)));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authenticated", true);
        body.put("subject", user.getName());
        body.put("name", displayName(user));

        // 走官方仓库接口取令牌，**不自己拼会话 key**。
        // 曾经按 OAuth2AuthorizedClient.class.getName() 扫会话属性，而实际
        // 存储键是 WebSessionServerOAuth2AuthorizedClientRepository 的类名，
        // 于是永远找不到——表现是"已登录但 tokenReady=false"，
        // 之后所有 /api/** 都是 401，看起来像令牌过期或权限配置错误
        return authorizedClients
                .loadAuthorizedClient(GatewaySecurityConfig.CLIENT_REGISTRATION_ID,
                        authentication, exchange)
                // 就绪时补上到期时间与 scope；未就绪时 map 不执行，
                // 下面的 defaultIfEmpty 补一个 tokenReady=false
                .map(client -> {
                    Instant expiresAt = client.getAccessToken().getExpiresAt();
                    Map<String, Object> ready = new LinkedHashMap<>(body);
                    ready.put("tokenReady", true);
                    ready.put("expiresAt", expiresAt == null ? null : expiresAt.toString());
                    ready.put("scopes", client.getAccessToken().getScopes());
                    return ResponseEntity.ok(ready);
                })
                // **不能写 body.put(...) 再返回同一个 body**：defaultIfEmpty 的参数
                // 是装配期求值的，那样无论令牌在不在都会改到 body
                .defaultIfEmpty(ResponseEntity.ok(tokenNotReady(body)));
    }

    private static Map<String, Object> tokenNotReady(Map<String, Object> body) {
        Map<String, Object> out = new LinkedHashMap<>(body);
        out.put("tokenReady", false);
        return out;
    }

    private static String displayName(OAuth2User user) {
        Object v = user.getAttributes().get("displayName");
        if (v != null && !String.valueOf(v).isBlank()) {
            return String.valueOf(v);
        }
        return user.getName();
    }
}
