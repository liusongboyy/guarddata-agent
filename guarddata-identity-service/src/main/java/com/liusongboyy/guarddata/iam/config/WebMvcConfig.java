package com.liusongboyy.guarddata.iam.config;

import com.liusongboyy.guarddata.common.core.exception.GlobalExceptionHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 把 common-core 的全局异常处理接进来。
 *
 * <p>用 {@code @Import} 而不是让组件扫描自己发现：{@code @RestControllerAdvice}
 * 在另一个 jar 的包里，默认的组件扫描（从 {@code IamApplication} 所在包往下）
 * 够不到它。够不到的表现是"业务异常返回 500 + Spring 默认错误结构"，
 * 而前端已经按统一信封写了解析——于是错误提示变成一片空白。
 *
 * <p>这是个反复出现的坑：新模块忘了这一行，功能全对，只有错误路径不对，
 * 而错误路径恰恰是测试覆盖最少的地方。
 */
@Configuration
@Import(GlobalExceptionHandler.class)
public class WebMvcConfig {
}
