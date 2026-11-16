package com.liusongboyy.guarddata.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * **仅 dev profile**：一键建立 BFF 会话。
 *
 * <h2>它解决什么问题</h2>
 *
 * <p>生产上拿会话只有一条路：浏览器走 OAuth2 授权码 + PKCE，
 * 中间必须有人在 IAM 的登录页里输入密码。那条路用脚本或 curl 复现不了。
 *
 * <p>所以 `dev` profile 下有一个直接建会话的端点——它向 IAM 的
 * `/iam/dev/token` 换一个管理员令牌，然后把令牌写进一个 **HttpOnly Cookie**。
 * 前端点「登录」即可进入。
 *
 * <h2>为什么用自建 Cookie 而不是 WebSession</h2>
 *
 * <p>最初把令牌放进 {@code WebSession} 的属性里。在这个服务上不生效：
 * 会话在 {@code /login} 里 {@code save()} 了、Cookie 也下发了，
 * 但后续请求拿到的始终是新会话（SESSION id 每次都在变）。
 * 根因是 WebFlux 的会话保存挂在响应提交的回调上，而 302 提前结束了处理链。
 *
 * <p>与其和这个时序较劲，不如用最直接的方式：一个 HttpOnly Cookie。
 * 它的生命周期、失效条件都是显式的，一眼能看懂。
 *
 * <h2>它为什么安全</h2>
 *
 * <p>{@code @Profile("dev")} 意味着**这个类在非 dev 环境里根本不存在**，
 * 不是"配开关关掉了"。少一个配置项就少一处"上线忘了关"。
 */
@RestController
@Profile("dev")
public class DevLoginController {

    private static final Logger log = LoggerFactory.getLogger(DevLoginController.class);

    /** 承载令牌的 Cookie。HttpOnly：JS 读不到，XSS 拿不走。 */
    static final String TOKEN_COOKIE = "GUARD_DEV_TOKEN";

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper json = new ObjectMapper();

    @Value("${dev.login.iam-base-url:http://127.0.0.1:9082}")
    private String iamBaseUrl;

    @Value("${dev.login.username:admin}")
    private String username;

    @Value("${dev.login.password:}")
    private String password;

    @GetMapping("/login")
    public Mono<ResponseEntity<Void>> login(
            @RequestParam(required = false) String redirect,
            ServerHttpResponse response) {
        String target = redirect == null || redirect.isBlank()
                ? "/app/incidents"
                : (redirect.startsWith("/") ? redirect : "/app/incidents");

        if (password == null || password.isBlank()) {
            return Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("X-Error", "dev.login.password 未配置")
                    .<Void>build());
        }

        return Mono.fromCallable(this::fetchToken)
                .map(token -> {
                    // Cookie 直接写进响应头：不依赖任何会话机制
                    ResponseCookie cookie = ResponseCookie.from(TOKEN_COOKIE, token)
                            .httpOnly(true)
                            // dev 环境是 http，SameSite=Lax 而不是 Strict：
                            // Strict 下从外部链接跳进来时不带 Cookie，
                            // 而 dev 时经常从文档里点链接
                            .sameSite("Lax")
                            .path("/")
                            .build();
                    // 直接写 Set-Cookie 头。用 addCookie 会把令牌值再编码一次
                    response.getHeaders().add("Set-Cookie", cookie.toString());

                    log.info("dev 登录成功（用户 {}），令牌已写入 HttpOnly Cookie", username);
                    return ResponseEntity.status(HttpStatus.FOUND)
                            .location(URI.create(target))
                            .<Void>build();
                })
                .onErrorResume(e -> {
                    log.error("dev 登录失败：{}", e.getMessage());
                    return Mono.just(ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                            .header("X-Error", "无法从 IAM 换取令牌：" + e.getMessage())
                            .<Void>build());
                });
    }

    /** 退出：清掉 Cookie。 */
    @GetMapping("/bff/logout")
    public Mono<ResponseEntity<Void>> logout(ServerHttpResponse response) {
        response.getHeaders().add("Set-Cookie", ResponseCookie
                .from(TOKEN_COOKIE, "")
                .httpOnly(true).path("/").maxAge(0).build().toString());
        return Mono.just(ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/app/login"))
                .<Void>build());
    }

    private String fetchToken() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", password);

        HttpResponse<String> resp = http.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(iamBaseUrl + "/iam/dev/token"))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            throw new IllegalStateException("IAM 返回 HTTP " + resp.statusCode()
                    + "：" + resp.body());
        }
        JsonNode node = json.readTree(resp.body());
        String token = node.path("access_token").asText(null);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("IAM 响应里没有 access_token");
        }
        return token;
    }
}
