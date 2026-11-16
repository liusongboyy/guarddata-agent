package com.liusongboyy.guarddata.iam;

import com.liusongboyy.guarddata.iam.config.IamProperties;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 身份服务入口。
 *
 * <p><strong>自建，不依赖任何外部 IAM。</strong>见 docs/adr/0004：
 * 复用别人的 IAM 会让本产品的每次发布都与那个系统耦合，
 * 而数据质量平台的用户（数据管理员、分析师、工程师）本来就是一小群人，
 * 共享账号的收益远小于耦合的成本。
 *
 * <p>{@code @MapperScan} 显式声明而不是靠注解扫描：漏一个包的表现是
 * {@code No qualifying bean}，而报错指向依赖它的 Service 构造参数——
 * 离真实原因很远。显式列出，新增包时这里会漏得很明显。
 */
@SpringBootApplication
@EnableConfigurationProperties(IamProperties.class)
@MapperScan({
        "com.liusongboyy.guarddata.iam.user",
        "com.liusongboyy.guarddata.iam.org",
        "com.liusongboyy.guarddata.iam.role",
        "com.liusongboyy.guarddata.iam.permission"
})
public class IamApplication {

    public static void main(String[] args) {
        SpringApplication.run(IamApplication.class, args);
    }
}
