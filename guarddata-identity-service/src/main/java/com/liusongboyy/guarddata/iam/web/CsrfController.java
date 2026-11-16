package com.liusongboyy.guarddata.iam.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 下发 CSRF token。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>本项目用 Cookie 承载 CSRF token（{@code CookieCsrfTokenRepository}），
 * 前端从 Cookie 读出来回填到请求头。但**Cookie 要等第一次响应才写入**，
 * 而登录是第一个 POST——不先 GET 一次拿到 Cookie，登录必然 403。
 *
 * <h2>为什么还要在 body 里返回一份</h2>
 *
 * <p>某些环境下浏览器会阻止前端读取 Cookie（HttpOnly 被误配、或用了
 * 不同的域）。返回一份到 body 让前端有一个可靠的来源，
 * 而 {@code securityContextRepository} 同时会把 Cookie 写上。
 *
 * <p>两处都给不会造成不一致：它们是同一个 token。
 */
@RestController
@RequestMapping("/iam/auth")
public class CsrfController {

    @GetMapping("/csrf")
    public ResponseEntity<Map<String, String>> csrf(HttpServletRequest request) {
        // 读 attribute 会**触发** token 的生成与写入 Cookie。
        // 直接返回 null 而不读它，Cookie 就不会被写——这是最容易搞错的一步
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (token == null) {
            token = (CsrfToken) request.getAttribute("_csrf");
        }
        String value = token == null ? "" : token.getToken();
        return ResponseEntity.ok(Map.of(
                "token", value,
                "headerName", token == null ? "X-XSRF-TOKEN" : token.getHeaderName()));
    }
}
