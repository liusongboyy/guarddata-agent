package com.liusongboyy.guarddata.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
import java.util.List;
import java.util.Map;

/**
 * BFF 的登录入口：账号密码 → IAM 验证 → 令牌写进 HttpOnly Cookie。
 *
 * <h2>密码只在这一次请求里出现</h2>
 *
 * <p>前端把账号密码 POST 到这里，网关转给 IAM 验证，**不在任何地方落地**——
 * 不进日志、不进会话、不写库。验证成功后拿到的是不透明令牌，
 * 而它被写进 HttpOnly Cookie：JS 读不到，XSS 拿不走。
 *
 * <h2>为什么由网关做而不是前端直连 IAM</h2>
 *
 * <p>浏览器只跟网关对话（架构约定）。若前端直连 IAM，就有两个问题：
 *
 * <ol>
 *   <li>跨域与 Cookie 的域/路径问题（IAM 与网关不同端口）</li>
 *   <li>令牌会出现在浏览器能读的地方——那就不是 BFF 了</li>
 * </ol>
 *
 * <h2>与 dev 一键登录的关系</h2>
 *
 * <p>那个端点（{@link DevLoginController}）只存在于 dev profile，跳过密码校验直接
 * 建会话——它是给"想快速看界面"的人用的。本类才是**真实的登录路径**，
 * 生产环境走它。
 */
@RestController
public class LoginController {

    private static final Logger log = LoggerFactory.getLogger(LoginController.class);

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ObjectMapper json = new ObjectMapper();

    @Value("${dev.login.iam-base-url:http://127.0.0.1:9082}")
    private String iamBaseUrl;

    /** 登录请求体。 */
    public record LoginBody(String username, String password) {
    }

    /**
     * 登录。
     *
     * @return 成功时 200 + Set-Cookie；失败时 401 + 统一话术
     */
    @PostMapping("/bff/login")
    public Mono<ResponseEntity<Map<String, Object>>> login(
            @RequestBody LoginBody body,
            ServerHttpResponse response) {
        if (body == null || body.username() == null || body.username().isBlank()
                || body.password() == null || body.password().isBlank()) {
            return Mono.just(ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "请输入账号与密码")));
        }

        return Mono.fromCallable(() -> authenticate(body.username(), body.password()))
                .map(result -> {
                    if (result.token == null) {
                        // **不区分"用户不存在"与"密码错"**——
                        // 区分它们等于给攻击者一个账号枚举接口
                        log.warn("登录失败：username={} 原因={}", body.username(), result.error);
                        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                                .body(Map.<String, Object>of(
                                        "ok", false,
                                        "message", "账号或密码不正确"));
                    }

                    ResponseCookie cookie = ResponseCookie.from(DevLoginController.TOKEN_COOKIE,
                                    result.token)
                            .httpOnly(true)
                            .sameSite("Lax")
                            .path("/")
                            .build();
                    response.getHeaders().add("Set-Cookie", cookie.toString());

                    // 用户名单独放一个**非 HttpOnly** 的 Cookie。
                    //
                    // 理由：令牌是 HttpOnly 的（JS 读不到，这是对的），
                    // 但界面要显示"当前是谁"。让 /bff/me 去内省令牌需要
                    // 客户端认证（/oauth2/introspect 是机密端点），
                    // 而网关持有的是用户令牌不是客户端凭证——那条路走不通。
                    //
                    // 用户名不是秘密（它就在页面上显示），所以放非 HttpOnly 的
                    // Cookie 是合适的选择。改名/显示名走 /bff/me 时再补。
                    ResponseCookie nameCookie = ResponseCookie
                            .from("GUARD_USERNAME", java.net.URLEncoder.encode(
                                    body.username(), java.nio.charset.StandardCharsets.UTF_8))
                            .httpOnly(false)
                            .sameSite("Lax")
                            .path("/")
                            .build();
                    response.getHeaders().add("Set-Cookie", nameCookie.toString());

                    log.info("登录成功：username={}", body.username());
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", true);
                    out.put("username", body.username());
                    return ResponseEntity.ok(out);
                })
                .onErrorResume(e -> {
                    log.error("登录时 IAM 不可达：{}", e.getMessage());
                    return Mono.just(ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                            .body(Map.of("ok", false,
                                    "message", "身份服务暂时不可用，请稍后重试")));
                });
    }

    /** 认证结果：要么有令牌，要么有原因。 */
    private record AuthResult(String token, String error) {
    }

    /**
     * 调 IAM 的登录接口。
     *
     * <p>两步：先取 CSRF token（IAM 的登录是会话鉴权，必须防 CSRF），
     * 再带它去登录。少了第一步会得到 403，而 403 看起来像"没权限"，
     * 真实原因是缺 CSRF token。
     *
     * <p>IAM 的登录成功响应里**带 accessToken**——那是它签发的不透明令牌。
     * 网关拿它放进 HttpOnly Cookie，浏览器看不到。这是 BFF 的核心：
     * 令牌从不进入 JS 可达的地方。
     */
    private AuthResult authenticate(String username, String password) throws Exception {
        // 1) 取 CSRF token。
        //
        // **路径与 Cookie 名都是 IAM 自己的约定，不要猜**：
        //   - 端点是 /iam/auth/csrf（不是 /csrf）
        //   - Cookie 是 GUARD_IAM_XSRF 与 GUARD_IAM_SESSION（不是 Spring 默认的 XSRF-TOKEN/SESSION），
        //     因为 Cookie 不区分端口，同主机上必须与网关/其它服务的会话 Cookie 分名
        //
        // 猜测的失败形态是 403 或"未返回 CSRF token"，而两者都不指向真实原因。
        HttpResponse<String> csrfResp = http.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(iamBaseUrl + "/iam/auth/csrf"))
                        .timeout(Duration.ofSeconds(5))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        String csrfToken = null;
        String sessionCookie = null;
        String xsrfCookie = null;
        for (Map.Entry<String, List<String>> e : csrfResp.headers().map().entrySet()) {
            for (String v : e.getValue()) {
                if (v.startsWith("GUARD_IAM_XSRF=")) {
                    xsrfCookie = v.substring(0, v.indexOf(';'));
                    csrfToken = v.substring("GUARD_IAM_XSRF=".length(), v.indexOf(';'));
                } else if (v.startsWith("GUARD_IAM_SESSION=")) {
                    sessionCookie = v.substring(0, v.indexOf(';'));
                }
            }
        }
        if (csrfToken == null) {
            return new AuthResult(null, "IAM 未返回 CSRF token");
        }

        // 2) 登录
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("password", password);

        HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                .uri(URI.create(iamBaseUrl + "/iam/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", csrfToken)
                // CSRF 与 session 必须来自同一次 GET，否则 IAM 认为不匹配
                .header("Cookie", java.util.stream.Stream.of(sessionCookie, xsrfCookie)
                        .filter(c -> c != null && !c.isBlank())
                        .collect(java.util.stream.Collectors.joining("; ")))
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build(),
                HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            return new AuthResult(null, "IAM 返回 HTTP " + resp.statusCode());
        }

        // IAM 的响应是统一信封 {code, message, data}，令牌在 data.accessToken
        JsonNode node = json.readTree(resp.body());
        String token = node.path("data").path("accessToken").asText(null);
        if (token == null || token.isBlank()) {
            return new AuthResult(null, "IAM 未返回 accessToken");
        }
        return new AuthResult(token, null);
    }
}
