package com.liusongboyy.guarddata.service;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * API 服务入口。
 *
 * <p>{@code @MapperScan} 显式列出每个 mapper 包。这在本项目里踩过两次：
 * 漏一个包的表现是 {@code No qualifying bean of type ...Mapper}，
 * 而报错指向依赖它的 Service 的构造参数——离真实原因（一个包没被扫到）很远。
 *
 * <p>{@code @EnableScheduling} 是 M2 的事件合并任务需要的。没有它
 * {@code @Scheduled} 方法**会被静默忽略**——不报错、不启动，
 * 表现是"告警再也不来了"，而日志里什么都没。这是最容易查错的一类失败。
 */
// 扫描根包而不是只扫 service 包：guarddata-common-core 里的
// GlobalExceptionHandler（@RestControllerAdvice）在 com.liusongboyy.guarddata.common 下，
// 默认扫描范围扫不到它——症状是**所有业务异常都变成 500**，
// 而错误信息里只有 "Internal Server Error"，真实原因在服务端日志里
@SpringBootApplication(scanBasePackages = "com.liusongboyy.guarddata")
@EnableScheduling
@EnableConfigurationProperties({
        com.liusongboyy.guarddata.service.channel.FeishuProperties.class,
        com.liusongboyy.guarddata.service.incident.IncidentProperties.class
})
@MapperScan({
        "com.liusongboyy.guarddata.service.datasource",
        "com.liusongboyy.guarddata.service.check",
        "com.liusongboyy.guarddata.service.incident",
        "com.liusongboyy.guarddata.service.attribution",
        "com.liusongboyy.guarddata.service.onboard"
})
public class GuarddataServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(GuarddataServiceApplication.class, args);
    }
}
