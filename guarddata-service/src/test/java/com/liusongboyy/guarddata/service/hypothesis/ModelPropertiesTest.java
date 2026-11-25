package com.liusongboyy.guarddata.service.hypothesis;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 模型配置的"配全了没有"判据。
 *
 * <p>判错的后果是：以为配了却没有 → 归因时抛异常拖垮整次归因；
 * 或者以为没配其实配了 → 明明能写假设却一直显示"模型未配置"。
 */
class ModelPropertiesTest {

    @Test
    @DisplayName("★ 缺 API key → 未配置（走降级，不报错）")
    void missingKeyIsNotConfigured() {
        var p = new ModelProperties();
        p.setApiKey(null);
        assertThat(p.configured()).isFalse();

        p.setApiKey("   ");
        assertThat(p.configured()).isFalse();
    }

    @Test
    @DisplayName("三项齐全才算配置好")
    void allThreeRequired() {
        var p = new ModelProperties();
        p.setApiKey("sk-test");
        assertThat(p.configured()).isTrue();

        p.setBaseUrl("");
        assertThat(p.configured()).isFalse();

        p.setBaseUrl("https://x");
        p.setModelName(null);
        assertThat(p.configured()).isFalse();
    }

    @Test
    @DisplayName("★ 温度固定为 0：同一份 findings 必须得到同一份措辞")
    void temperatureIsPinned() {
        assertThat(ModelProperties.TEMPERATURE).isEqualTo(0.0);
    }

    @Test
    @DisplayName("有合理的默认 base-url 与模型名，只需给 key")
    void sensibleDefaults() {
        var p = new ModelProperties();
        assertThat(p.getBaseUrl()).isNotBlank();
        assertThat(p.getModelName()).isNotBlank();
        assertThat(p.getMaxTokens()).isPositive();

        p.setApiKey("sk-test");
        assertThat(p.configured())
                .as("只给 key 就该能工作——本地开发不该被要求配全四项")
                .isTrue();
    }
}
