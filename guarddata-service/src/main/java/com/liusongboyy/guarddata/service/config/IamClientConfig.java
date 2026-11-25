package com.liusongboyy.guarddata.service.config;

import com.liusongboyy.iam.client.IamIntrospector;
import com.liusongboyy.iam.client.IamPermissionReporter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * IAM 客户端装配。
 *
 * <h2>身份不归本服务</h2>
 *
 * <p>用户、组织、角色、功能权限由 <b>iam-platform</b> 统一提供（独立仓库与独立
 * 部署）。本服务只做两件事：把不透明令牌换成主体、把自己的权限清单上报给它。
 *
 * <p>这正是 ADR-0006 的结论：自建 IAM 的代价（一套用户管理、一套登录页、
 * 一套权限配置界面）换不来任何差异化的价值，而账号体系本来就该是全公司一套。
 *
 * <h2>返回具体类型 {@link IamIntrospector}，不是 {@code OpaqueTokenIntrospector} 接口</h2>
 *
 * <p>这是个实测踩到的坑。返回接口类型时，Spring Boot 4 的
 * {@code ReactiveOpaqueTokenIntrospectionClientConfiguration} 会认为
 * "需要它来建 reactive 内省器"，于是去实例化
 * {@code SpringReactiveOpaqueTokenIntrospector}——而本服务是纯 WebMVC，
 * classpath 上没有 {@code BodyInserter}，启动直接失败：
 *
 * <pre>
 * Error creating bean 'reactiveOpaqueTokenIntrospector' ...
 * Factory method threw exception: org/springframework/web/reactive/function/BodyInserter
 * </pre>
 *
 * <p>报错指向 reactive 的类，而真实原因是我们只想要一个 servlet 侧的内省器。
 * 返回具体类型让自动配置的 {@code @ConditionalOnMissingBean(OpaqueTokenIntrospector.class)}
 * 不把它当成"用户已经提供了 reactive 的"。
 *
 * <h2>缓存 30 秒</h2>
 *
 * <p>比 IAM 自己的权限缓存（5 秒）长：本服务看到的角色变化最多延迟 30 秒，
 * 而那是可接受的；换来的是每次 API 调用不必往返 IAM。
 */
@Configuration
public class IamClientConfig {

    @Bean
    public IamIntrospector iamIntrospector(
            @Value("${guarddata.iam.base-url:http://127.0.0.1:9000}") String baseUrl,
            @Value("${guarddata.iam.introspect-cache-seconds:30}") long cacheSeconds,
            ObjectProvider<StringRedisTemplate> redisProvider) {
        // ObjectProvider：没有 Redis 时不报错，退化为无缓存（只是慢，不影响正确性）
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        return new IamIntrospector(baseUrl, redis, Duration.ofSeconds(cacheSeconds));
    }

    /**
     * 权限上报。
     *
     * <h2>密钥缺失时返回 null，而不是装配一个调用时才报错的实例</h2>
     *
     * <p>本地只跑服务、不连 IAM 是正常场景（改前端、跑单测）。那时不该因为
     * "没配上报密钥"就让启动日志里多一条告警——告警多了就没人看了。
     *
     * <p>调用方 {@code PermissionReporter} 用 {@code ObjectProvider} 取它，
     * 拿不到就跳过上报。
     */
    @Bean
    public IamPermissionReporter iamPermissionReporter(
            @Value("${guarddata.iam.base-url:http://127.0.0.1:9000}") String baseUrl,
            @Value("${guarddata.app-code:guard}") String appCode,
            @Value("${guarddata.iam.client-id:guard-resource-server}") String clientId,
            @Value("${guarddata.iam.client-secret:}") String clientSecret) {
        if (clientSecret == null || clientSecret.isBlank()) {
            return null;
        }
        return new IamPermissionReporter(baseUrl, appCode, clientId, clientSecret);
    }
}
