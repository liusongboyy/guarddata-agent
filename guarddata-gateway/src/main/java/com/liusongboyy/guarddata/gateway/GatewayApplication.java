package com.liusongboyy.guarddata.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 网关入口。
 *
 * <h2>它在架构里的位置</h2>
 *
 * <p>唯一入口：浏览器只与它对话，它把请求路由到 service，并把
 * <b>令牌留在网关</b>（BFF 模式）——浏览器拿到的是会话 Cookie，
 * 而不是 access token。这样 XSS 拿不到令牌。
 *
 * <h2>M0 阶段它做什么</h2>
 *
 * <p>只做路由骨架 + BFF 会话 + 令牌中继。渠道（飞书）、限流、CORS
 * 在 M2/M4 落地。
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
