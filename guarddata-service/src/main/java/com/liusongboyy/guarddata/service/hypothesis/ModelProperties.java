package com.liusongboyy.guarddata.service.hypothesis;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 写假设用的模型配置。
 *
 * <p><b>密钥没有默认值。</b>缺失时 {@link HypothesisModelConfig} 返回 null，
 * 归因走降级路径（确定性文本 + 明确标注"模型未配置"）。
 * 不给默认值是因为一个可用的默认 key 会被一路带到生产。
 */
@ConfigurationProperties(prefix = "guarddata.model")
public class ModelProperties {

    /** OpenAI 兼容的 base-url。 */
    private String baseUrl = "https://ark.cn-beijing.volces.com/api/coding/v3";

    /** API key。缺失时功能降级，不报错。 */
    private String apiKey;

    private String modelName = "deepseek-v4-1-flash-261017";

    /**
     * 温度**固定为 0**。
     *
     * <p>假设生成是"把已知事实写成句子"，不是创作。温度大于 0 会让同一个
     * findings 集合重跑产出不同措辞，而用户会拿两次的结果对比——
     * 那时"为什么这次说得不一样"就是一个无法回答的问题。
     *
     * <p>刻意做成常量而不是配置项：给了配置就等于开了"让它更有创意"的后门，
     * 而那个方向与本产品的立身之本相反。
     */
    public static final double TEMPERATURE = 0.0;

    /** 输出上限。1–3 条假设，每条两句话，2048 足够。 */
    private int maxTokens = 2048;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
    }

    /** 配全了没有。缺任一项都走降级。 */
    public boolean configured() {
        return notBlank(apiKey) && notBlank(baseUrl) && notBlank(modelName);
    }

    private static boolean notBlank(String v) {
        return v != null && !v.isBlank();
    }
}
