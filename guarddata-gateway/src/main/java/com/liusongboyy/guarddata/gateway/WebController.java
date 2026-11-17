package com.liusongboyy.guarddata.gateway;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 会话状态。
 *
 * <h2>`/bff/me` 为什么不转发到 service</h2>
 *
 * <p>它回答的是"这个浏览器的会话还活着吗"，答案在网关。
 * 转发到 service 会得到永远 401（service 不看 Cookie），
 * 而前端据此会以为用户没登录。
 *
 * <h2>两种会话来源</h2>
 *
 * <p>与 {@link TokenRelayFilter} 一致：dev 的 HttpOnly Cookie，
 * 或 OAuth2 授权客户端。前端只关心「登录了没有」，不关心是哪种。
 */
@RestController
public class WebController {

    /**
     * @return 未登录时 401 **JSON**（不抛异常，让前端能正常处理）
     */
    @GetMapping("/bff/me")
    public Mono<ResponseEntity<Map<String, Object>>> me(
            @AuthenticationPrincipal OidcUser user,
            ServerWebExchange exchange) {
        // dev 一键登录：有令牌 Cookie 就算已登录。
        // **不校验令牌内容**——它的有效性由下游 service 判（内省），
        // 这里只回答"这个浏览器有没有带令牌"
        var tokenCookie = exchange.getRequest().getCookies()
                .getFirst(DevLoginController.TOKEN_COOKIE);
        if (tokenCookie != null && tokenCookie.getValue() != null
                && !tokenCookie.getValue().isBlank()) {
            // 用户名来自登录时写入的非 HttpOnly Cookie（见 LoginController 的说明）。
            // 取不到时退回 "已登录"——宁可显示得含糊，也不要让会话状态查询失败
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("authenticated", true);
            var nameCookie = exchange.getRequest().getCookies().getFirst("GUARD_USERNAME");
            String username = "";
            if (nameCookie != null && nameCookie.getValue() != null) {
                try {
                    username = java.net.URLDecoder.decode(nameCookie.getValue(),
                            java.nio.charset.StandardCharsets.UTF_8);
                } catch (RuntimeException ignored) {
                    // Cookie 被改坏时当作没取到
                }
            }
            body.put("subject", username);
            body.put("name", username.isBlank() ? "已登录" : username);
            return Mono.just(ResponseEntity.ok(body));
        }

        if (user == null) {
            return Mono.just(ResponseEntity.status(401)
                    .body(Map.of("authenticated", false)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("authenticated", true);
        body.put("subject", user.getSubject() == null ? "" : user.getSubject());
        body.put("name", user.getClaimAsString("name") == null
                ? user.getSubject() : user.getClaimAsString("name"));
        return Mono.just(ResponseEntity.ok(body));
    }
}
