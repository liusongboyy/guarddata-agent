package com.liusongboyy.guarddata.service.config;

import com.liusongboyy.guarddata.iam.client.IamIntrospector;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 令牌内省。
 *
 * <p>指向的 IAM 地址来自配置，**与 IAM 部署在哪无关**——这正是
 * ADR-0004 说"自建 IAM 是可逆选择"的技术依据：将来要与别的系统共用，
 * 只需改 {@code guarddata.iam.base-url}。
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
            @Value("${guarddata.iam.base-url:http://127.0.0.1:9082}") String baseUrl,
            @Value("${guarddata.iam.introspect-cache-seconds:30}") long cacheSeconds,
            ObjectProvider<StringRedisTemplate> redisProvider) {
        // ObjectProvider：没有 Redis 时不报错，退化为无缓存（只是慢，不影响正确性）
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        return new IamIntrospector(baseUrl, redis, Duration.ofSeconds(cacheSeconds));
    }
}
