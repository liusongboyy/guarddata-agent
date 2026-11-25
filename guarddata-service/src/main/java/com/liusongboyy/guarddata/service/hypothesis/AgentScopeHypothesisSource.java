package com.liusongboyy.guarddata.service.hypothesis;

import com.liusongboyy.guarddata.engine.hypothesis.HypothesisSource;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 用 agentscope 的 OpenAI 兼容模型写假设。
 *
 * <h2>它只做一件事：把提示发出去，把文本拿回来</h2>
 *
 * <p>所有校验（数字白名单、可操作性、分档）都在 engine 的
 * {@code HypothesisWriter} 里，与模型无关。所以这里可以**换任何模型**
 * 而不影响结论的可信度——那是 ADR-0002 的直接结果。
 *
 * <h2>{@code nativeStructuredOutputWithTools(false)} 必须是 false</h2>
 *
 * <p>chatdata 的 spike E3 实测：置 true 时结构化输出**必然失败**，报
 * {@code No structured output in message metadata}，且网关接受请求（不是 400）
 * 但返回内容解析不了——报错与真实原因相距甚远。
 *
 * <p>本项目**不用结构化输出**（要的是自由文本，由 engine 解析），
 * 所以这里把两项都关掉，少一层可能出错的地方。
 *
 * <h2>没有工具、没有会话</h2>
 *
 * <p>它不需要查任何东西——findings 已经算好了塞在提示里。
 * 给它工具反而危险：模型会去"自己查一下"，而那些查询既没经过只读校验，
 * 也没进审计。
 */
public class AgentScopeHypothesisSource implements HypothesisSource {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeHypothesisSource.class);

    /**
     * 系统提示。
     *
     * <p>与用户提示里的要求有重复，这是刻意的：系统提示对模型的影响更硬，
     * 而"不许编数字"这条是本产品的立身之本，值得说两遍。
     */
    private static final String SYS = """
            你是严谨的数据质量分析师。你只根据给定的事实写结论，绝不编造数字。
            如果事实不足以判断原因，就明说「证据不足」。""";

    private final Model model;

    public AgentScopeHypothesisSource(ModelProperties props) {
        this.model = OpenAIChatModel.builder()
                .apiKey(props.getApiKey())
                .modelName(props.getModelName())
                .baseUrl(props.getBaseUrl())
                // 不用结构化输出：要自由文本，由 engine 解析与校验
                .nativeStructuredOutput(false)
                .nativeStructuredOutputWithTools(false)
                .generateOptions(GenerateOptions.builder()
                        // 温度固定 0：同一份 findings 必须得到同一份措辞
                        .temperature(ModelProperties.TEMPERATURE)
                        .maxTokens(props.getMaxTokens())
                        .build())
                .build();
    }

    @Override
    public String generate(String prompt) {
        ReActAgent agent = ReActAgent.builder()
                .name("hypothesis")
                .sysPrompt(SYS)
                .model(model)
                .build();

        RuntimeContext ctx = RuntimeContext.builder()
                .userId("guarddata")
                // 每次生成都是独立的：假设不该受上一次的影响
                .sessionId("hypothesis-" + System.nanoTime())
                .build();

        // **只传 UserMessage。** 系统提示已由 builder.sysPrompt 给了；
        // 再塞一条 SystemMessage 会被 agentscope 直接拒绝
        // （chatdata 踩过：异常被吞、退回确定性文本，于是"模型写结论"
        // 看起来一直正常，实际从未成功过）
        //
        // 用 streamEvents + blockLast 而不是 call()：
        // call() 返回 Mono，而这里要的是同步结果——归因本身是同步路径，
        // 把它改成响应式会让整条链路多一层 subscribe，收益为零。
        // 另外流式事件里能拿到 token 用量，为将来的费用记账留了口子。
        AtomicReference<Msg> result = new AtomicReference<>();
        AtomicReference<long[]> tokens = new AtomicReference<>(new long[]{0, 0});

        agent.streamEvents(List.of(new UserMessage(prompt)), ctx)
                .doOnNext(e -> {
                    if (e instanceof io.agentscope.core.event.ModelCallEndEvent end
                            && end.getUsage() != null) {
                        tokens.updateAndGet(a -> new long[]{
                                a[0] + end.getUsage().getInputTokens(),
                                a[1] + end.getUsage().getOutputTokens()});
                    } else if (e instanceof io.agentscope.core.event.AgentResultEvent done) {
                        result.set(done.getResult());
                    }
                })
                .blockLast();

        Msg reply = result.get();
        if (reply == null) {
            log.warn("模型没有返回内容");
            return null;
        }
        log.debug("假设生成完成 tokens: in={} out={}", tokens.get()[0], tokens.get()[1]);

        String text = reply.getTextContent();
        return text == null || text.isBlank() ? null : text.trim();
    }
}
