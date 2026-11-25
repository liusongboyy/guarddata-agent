package com.liusongboyy.guarddata.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.session.data.redis.config.annotation.web.server.EnableRedisWebSession;

/**
 * 网关入口。
 *
 * <h2>它在架构里的位置</h2>
 *
 * <p>唯一入口：浏览器只与它对话，它把请求路由到 service 与 IAM，并把
 * <b>令牌留在网关</b>（BFF 模式）——浏览器拿到的是会话 Cookie，
 * 而不是 access token。这样 XSS 拿不到令牌。
 *
 * <h2>身份从哪来</h2>
 *
 * <p>不归本仓库。登录跳 IAM 的授权端点，令牌由 IAM 签发（不透明引用令牌），
 * 网关只在会话里保存它并转发。见 docs/adr/0006。
 *
 * <h2>为什么必须 {@code @EnableRedisWebSession}</h2>
 *
 * <p>只引 {@code spring-session-data-redis} 依赖<b>不会</b>让 WebFlux 会话落 Redis——
 * 那需要显式开启。缺了它的表现很隐蔽：
 *
 * <ul>
 *   <li>会话存在进程内存里，进程一重启，BFF 就"登录状态还在、令牌没了"</li>
 *   <li>多实例部署时请求打到另一个实例，会话直接消失</li>
 *   <li>{@code /bff/me} 仍返回 {@code authenticated=true}（会话里还有 OAuth2User），
 *       但 {@code tokenReady=false}，之后所有 {@code /api/**} 都是 401</li>
 * </ul>
 *
 * <p>最后一条最容易误判：看起来像"令牌过期"或"权限配置错了"，实际是会话存储没生效。
 */
@SpringBootApplication
@EnableRedisWebSession
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
