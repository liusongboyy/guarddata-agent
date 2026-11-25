package com.liusongboyy.guarddata.engine.hypothesis;

/**
 * 生成"可能原因"的模型接口。**只有措辞，不产判定。**
 *
 * <h2>为什么它是一个接口而不是直接依赖 agentscope</h2>
 *
 * <p>engine 不带 Spring 依赖，也不该绑定某一个 agent 框架——这是 ADR-0002
 * 「判定是确定性的」的工程实现：换模型、换框架都不该影响判定逻辑，
 * 而判定逻辑全部在 engine 里。
 *
 * <p>另外，测试只需要一个返回固定文本的桩，不必起一个模型。
 *
 * <h2>模型不能配置时的行为</h2>
 *
 * <p>返回 {@code null}。调用方退回 {@link NumberWhitelist#deterministicSummary}
 * 的机械拼接，并在界面上标注「完整归因不可用（模型未配置）」——
 * 让人知道"这是原始事实，不是模型写的"。
 */
public interface HypothesisSource {

    /**
     * @param prompt  已经把 findings 与异常描述编好的提示
     * @return 模型的原始输出；不可用或失败时为 null
     */
    String generate(String prompt);
}
