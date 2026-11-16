package com.liusongboyy.guarddata.service;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * API 服务入口。
 *
 * <p>{@code @MapperScan} 显式列出每个 mapper 包。这在本项目里踩过两次：
 * 漏一个包的表现是 {@code No qualifying bean of type ...Mapper}，
 * 而报错指向依赖它的 Service 的构造参数——离真实原因（一个包没被扫到）很远。
 */
@SpringBootApplication
@MapperScan({
        "com.liusongboyy.guarddata.service.datasource"
})
public class GuarddataServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(GuarddataServiceApplication.class, args);
    }
}
