package com.liusongboyy.guarddata.service.hypothesis;

import com.liusongboyy.guarddata.engine.hypothesis.HypothesisSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 假设生成用的模型装配。
 *
 * <h2>配置不全时返回 null，而不是一个会抛异常的实例</h2>
 *
 * <p>本地只跑判定、不配模型是**正常场景**。那时归因应当照常给出 findings，
 * 只是没有"可能原因"那几句措辞——由 {@code HypothesisWriter} 降级成
 * 确定性文本并标注「模型未配置」。
 *
 * <p>如果这里抛异常，症状是**整个服务起不来**，而真实原因只是没配 API key——
 * 那太荒谬了。
 *
 * <h2>为什么 Bean 名带限定符</h2>
 *
 * <p>将来可能不止一个 {@code HypothesisSource}（比如换供应商做 A/B）。
 * 现在只有一个，但注入点已经用 {@code ObjectProvider} 取，天然支持多个。
 */
@Configuration
@EnableConfigurationProperties(ModelProperties.class)
public class HypothesisModelConfig {

    private static final Logger log = LoggerFactory.getLogger(HypothesisModelConfig.class);

    @Bean
    @Qualifier("hypothesisModel")
    public HypothesisSource hypothesisSource(ModelProperties props) {
        if (!props.configured()) {
            log.info("未配置模型（guarddata.model.api-key 为空），假设生成将降级为确定性文本");
            return null;
        }
        log.info("假设生成模型已装配：{} @ {}", props.getModelName(), props.getBaseUrl());
        return new AgentScopeHypothesisSource(props);
    }
}
