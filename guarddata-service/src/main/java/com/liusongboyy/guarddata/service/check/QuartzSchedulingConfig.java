package com.liusongboyy.guarddata.service.check;

import org.quartz.spi.TriggerFiredBundle;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.quartz.autoconfigure.SchedulerFactoryBeanCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.quartz.SpringBeanJobFactory;

/**
 * Quartz 装配。
 *
 * <h2>为什么需要自定义 JobFactory</h2>
 *
 * <p>Quartz 默认用反射 new 出 Job 实例，那些实例**不经过 Spring 容器**——
 * 所以 {@code @Autowired} 一律无效，注入的字段全是 null。
 *
 * <p>症状是"Job 跑了但什么都没做"，日志里一条异常都没有（如果 Job 里
 * 判了 null 就 return 的话）。这是 Quartz + Spring 最常见的一个坑。
 *
 * <p>{@link SpringBeanJobFactory} 的 {@code createJobInstance} 可以被子类
 * 接管：拿到实例后交给 {@link AutowireCapableBeanFactory} 做依赖注入。
 *
 * <h2>持久化 JobStore 的配置在哪</h2>
 *
 * <p>在 {@code application.yml} 的 {@code spring.quartz.*}：
 * {@code job-store-type: jdbc} + {@code initialize-schema: never}
 * （表由 {@code sql/11-quartz-tables.sql} 建，不交给 Spring 自动建——
 * 生产账号通常没有 DDL 权限）。
 */
@Configuration
public class QuartzSchedulingConfig {

    @Bean
    public SchedulerFactoryBeanCustomizer quartzAutowiringCustomizer(
            AutowireCapableBeanFactory beanFactory) {
        return factory -> factory.setJobFactory(new AutowiringSpringBeanJobFactory(beanFactory));
    }

    /**
     * 让 Quartz 创建出来的 Job 实例走 Spring 的依赖注入。
     */
    static class AutowiringSpringBeanJobFactory extends SpringBeanJobFactory {

        private final AutowireCapableBeanFactory beanFactory;

        AutowiringSpringBeanJobFactory(AutowireCapableBeanFactory beanFactory) {
            this.beanFactory = beanFactory;
        }

        @Override
        protected Object createJobInstance(TriggerFiredBundle bundle) throws Exception {
            Object job = super.createJobInstance(bundle);
            // autowireBean：按类型注入字段/setter，不触发生命周期回调
            // （Quartz 会自己管理 Job 的生命周期，再走一遍 @PostConstruct 会重复）
            beanFactory.autowireBean(job);
            return job;
        }
    }
}
