package com.liusongboyy.guarddata.service.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 前端 SPA 的 history 模式回退。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>前端用 history 模式路由（`/app/incidents` 而不是 `/#/incidents`）。
 * 用户在 `/app/incidents` 刷新时，浏览器直接请求这个路径——
 * 而静态目录里只有 `app/index.html` 与 `app/assets/*`，没有 `app/incidents`。
 * 结果是 404，用户看到错误页而不是应用。
 *
 * <h2>三条必须同时做对的事</h2>
 *
 * <ol>
 *   <li><b>静态资源优先</b>：`/app/assets/**` 必须由资源处理器直接返回，
 *       不能被回退规则截走。否则浏览器拿到的 `script` 内容是 HTML，
 *       报 `Unexpected token '<'`——症状是白屏 + MIME 类型错误，
 *       离真实原因（回退规则写宽了）很远</li>
 *   <li><b>回退规则只命中"看起来像前端路由"的路径</b>：
 *       不含文件扩展名。`/app/incidents` 命中，`/app/x.js` 不命中</li>
 *   <li><b>回退目标不能再被回退规则命中</b>。最初写了两条
 *       {@code addViewController}（`/app/{path}` 与 `/app/**`），
 *       其中 `/app/**` 把转发后的 `/app/index.html` 也匹配上了，
 *       于是无限转发直到 {@code StackOverflowError}。
 *       现在只留一条，且用正则排除 `.html`</li>
 * </ol>
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 显式声明静态资源映射并排在回退之前。
        // Spring 默认已映射 classpath:/static/，这里重声明是为了让顺序明确
        registry.addResourceHandler("/app/assets/**")
                .addResourceLocations("classpath:/static/app/assets/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // /app 与 /app/ 自身：直接转发到 index.html
        registry.addViewController("/app").setViewName("forward:/app/index.html");
        registry.addViewController("/app/").setViewName("forward:/app/index.html");
        // 单条规则：/app/ 之后是不含点号的路径段（可多段），
        // 且**不能是 index.html 自身**——否则转发目标又命中规则，无限递归
        registry.addViewController("/app/{path:(?!index\\.html)[^\\.]*}")
                .setViewName("forward:/app/index.html");
        registry.addViewController("/app/{path1:[^\\.]*}/{path2:[^\\.]*}")
                .setViewName("forward:/app/index.html");
        registry.addViewController("/app/{path1:[^\\.]*}/{path2:[^\\.]*}/{path3:[^\\.]*}")
                .setViewName("forward:/app/index.html");
    }
}
