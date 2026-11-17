package com.liusongboyy.guarddata.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;

/**
 * 退出登录。
 *
 * <h2>为什么不在 DevLoginController 里</h2>
 *
 * <p>那个类标了 {@code @Profile("dev")}，把它放在那里意味着**生产环境没有登出**——
 * 用户点"退出"会 404，而界面上按钮还在。这是最容易漏的一类缺口：
 * 功能只在开发环境验证过。
 *
 * <h2>它要清两样东西</h2>
 *
 * <ol>
 *   <li>dev 的令牌 Cookie（{@code GUARD_DEV_TOKEN}）</li>
 *   <li>OAuth2 的会话（{@code SESSION}）——生产路径用这个</li>
 * </ol>
 *
 * <p>只清一个的话，另一种登录方式建立的会话还在，用户"退出"后刷新又进去了。
 */
@RestController
public class LogoutController {

    private static final Logger log = LoggerFactory.getLogger(LogoutController.class);

    /** 前端登录页。退出后回到它。 */
    private static final String LOGIN_PAGE = "/app/login";

    @GetMapping("/bff/logout")
    public Mono<ResponseEntity<Void>> logout(ServerWebExchange exchange,
                                             ServerHttpResponse response) {
        clearCookies(response);

        // 2) 让 Spring Security 清掉会话并作废它。
        //    直接用 session.invalidate() 而不是走 Security 的 logout handler：
        //    后者会发一个自己的重定向，与这里要回前端登录页冲突
        return exchange.getSession()
                .flatMap(session -> session.invalidate())
                .onErrorResume(e -> {
                    // 会话可能已经不存在（重复点退出）。不是错误
                    log.debug("退出时会话已失效：{}", e.getMessage());
                    return Mono.empty();
                })
                .thenReturn(ResponseEntity.status(HttpStatus.FOUND)
                        .location(URI.create(LOGIN_PAGE))
                        .<Void>build());
    }

    /** POST 版本：前端用 fetch 调用时用。 */
    @org.springframework.web.bind.annotation.PostMapping("/bff/logout")
    public Mono<ResponseEntity<Void>> logoutPost(ServerWebExchange exchange,
                                                 ServerHttpResponse response) {
        return logout(exchange, response);
    }

    /**
     * 清掉所有会话相关的 Cookie。
     *
     * <p>**必须全清**：漏一个的症状是"退出后刷新又进去了"。
     * 当前有两个——令牌（HttpOnly）与用户名（非 HttpOnly）。
     * 将来加 Cookie 时这里要同步。
     */
    private static void clearCookies(ServerHttpResponse response) {
        for (String name : new String[]{"GUARD_DEV_TOKEN", "GUARD_USERNAME"}) {
            response.getHeaders().add("Set-Cookie", ResponseCookie
                    .from(name, "")
                    .httpOnly(name.equals("GUARD_DEV_TOKEN"))
                    .path("/")
                    .maxAge(0)
                    .sameSite("Lax")
                    .build()
                    .toString());
        }
    }
}
