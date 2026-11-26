package com.liusongboyy.guarddata.engine.hypothesis;

import com.liusongboyy.guarddata.engine.attribution.Finding;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 假设生成：把 findings 交给模型，产出 1–3 条可能原因。**编排在 engine，纯逻辑。**
 *
 * <h2>三道闸门，任一不过就整条丢弃</h2>
 *
 * <ol>
 *   <li><b>数字白名单</b>（{@link NumberWhitelist}）：输出里的数字必须在
 *       evidence 里出现过。编一个数字 → 整条丢弃</li>
 *   <li><b>可操作性</b>（{@link ActionabilityChecker}）：建议必须指向
 *       表名/列名/维度/时间窗之一。「加强监控」这类 → 丢弃</li>
 *   <li><b>分档</b>（{@link Hypothesis.Tier}）：只有 SUPPORTED 进告警卡片</li>
 * </ol>
 *
 * <h2>全部不合格时输出「证据不足」，不编一个</h2>
 *
 * <p>这是需求 F6.4 的硬要求，也是本产品与"让 LLM 随便说说"的根本区别。
 * 一条编出来的假设会摧毁整套结论的可信度——用户一旦发现某条是瞎猜的，
 * 就会怀疑所有条。
 */
public final class HypothesisWriter {

    /** 最多产出几条。再多，人会一条也不看。 */
    public static final int MAX_HYPOTHESES = 3;

    /**
     * 允许引用的"结构性数字"：归因阈值。
     *
     * <p>见 {@link NumberWhitelist#violation(String, List, Set)} 的说明——
     * 模型会用它解释"为什么那几个维度没归因到"，而那个 67% 是算法参数
     * 而不是算出来的数，不在 evidence 里。
     *
     * <p>常量而不是配置项：阈值目前只有一处定义
     * （{@code Adtributor.DEFAULT_THRESHOLD}），传进来的话调用方就得
     * 记得传，而漏传的表现是"一条正确的解释被丢掉"。
     */
    private static final java.util.Set<java.math.BigDecimal> STRUCTURAL_NUMBERS =
            java.util.Set.of(java.math.BigDecimal.valueOf(
                    com.liusongboyy.guarddata.engine.attribution.Adtributor.DEFAULT_THRESHOLD));

    /**
     * 最近一次模型调用的失败原因。
     *
     * <p>用 ThreadLocal 而不是改返回值：{@link Result} 是给界面用的契约，
     * 塞一个"调试字段"进去会让人以为它是有意义的数据。
     * 而失败原因只该进日志。
     *
     * <p>用完不清——下一次调用会覆盖。留着比清掉好：排查时能读到
     * "上一次为什么失败"。
     */
    private static final ThreadLocal<String> MODEL_ERROR = new ThreadLocal<>();

    /** 取走最近一次模型失败原因；没有时返回 null。 */
    public static String lastModelError() {
        return MODEL_ERROR.get();
    }

    private HypothesisWriter() {
    }

    /**
     * 一次生成的结果。
     *
     * @param hypotheses   通过全部闸门的假设（已分档）
     * @param rejected     被丢弃的（带原因，供排查与界面"为什么少了"）
     * @param modelUsed    模型是否真的参与了；false 表示走了机械拼接降级
     * @param fallbackText 降级时的确定性摘要；非降级时为 null
     */
    public record Result(
            List<Hypothesis> hypotheses,
            List<Hypothesis> rejected,
            boolean modelUsed,
            String fallbackText
    ) {
        public Result {
            hypotheses = hypotheses == null ? List.of() : List.copyOf(hypotheses);
            rejected = rejected == null ? List.of() : List.copyOf(rejected);
        }

        /** 能否进告警卡片的内容。 */
        public List<Hypothesis> cardEligible() {
            return hypotheses.stream().filter(Hypothesis::cardEligible).toList();
        }

        public boolean empty() {
            return hypotheses.isEmpty();
        }

        /** 界面要显示的一句话：为什么没有假设。 */
        public String emptyReason() {
            if (!hypotheses.isEmpty()) {
                return null;
            }
            if (!modelUsed) {
                return "完整归因不可用（模型未配置）。下面是确定性事实的原文。";
            }
            return "证据不足以给出可能原因。已排除 " + rejected.size() + " 条不合格的推断。";
        }
    }

    /**
     * 生成假设。
     *
     * @param source   模型；**null 表示未配置**，走降级
     * @param findings 归因产出的事实
     * @param context  可操作性校验的上下文
     * @param prompt   已经拼好的提示
     */
    public static Result write(HypothesisSource source, List<Finding> findings,
                               ActionabilityChecker.Context context, String prompt) {
        if (findings == null || findings.isEmpty()) {
            return new Result(List.of(), List.of(), false, null);
        }

        // ── 降级：模型不可用 ──
        if (source == null) {
            return new Result(List.of(), List.of(), false,
                    NumberWhitelist.deterministicSummary(findings));
        }

        String raw;
        try {
            raw = source.generate(prompt);
        } catch (RuntimeException e) {
            // 模型调用失败也是降级，不是错误：归因的确定性部分已经算完了，
            // 缺的只是措辞。让整次归因失败等于因为"写得不好"而丢掉结论
            //
            // **但不能静默**：降级与"模型真没配"在界面上长得一样，
            // 而排查方向完全不同（一个查配置，一个查连接/密钥/额度）
            MODEL_ERROR.set(e.getClass().getSimpleName() + ": " + e.getMessage());
            return new Result(List.of(), List.of(), false,
                    NumberWhitelist.deterministicSummary(findings));
        }
        if (raw == null || raw.isBlank()) {
            return new Result(List.of(), List.of(), false,
                    NumberWhitelist.deterministicSummary(findings));
        }

        List<Hypothesis> accepted = new ArrayList<>();
        List<Hypothesis> rejected = new ArrayList<>();

        for (String block : splitBlocks(raw)) {
            Hypothesis h = parseOne(block, findings, context);
            if (h.accepted()) {
                if (accepted.size() < MAX_HYPOTHESES) {
                    accepted.add(h);
                }
            } else {
                rejected.add(h);
            }
        }

        return new Result(accepted, rejected, true, null);
    }

    /**
     * 切分模型的输出。
     *
     * <p>约定的格式：每条假设一行，或以编号开头。切不开时把整段当一条——
     * 那至少还能过白名单校验，而"因为格式不对就全丢"会让模型的一次
     * 格式抖动变成一次彻底失败。
     */
    static List<String> splitBlocks(String raw) {
        List<String> out = new ArrayList<>();
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            // 去掉行首编号：1. / 1) / - / ① 等
            t = t.replaceFirst("^(?:\\d+[.、)]|[-*•]|[①②③④⑤])\\s*", "");
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        if (out.isEmpty()) {
            out.add(raw.trim());
        }
        return out;
    }

    /**
     * 校验并分档一条假设。
     *
     * <p>分档规则：引用的数字**全部**能在 evidence 里找到 → {@code SUPPORTED}；
     * 有一条找不到 → 整条丢弃（不是降档——那等于让编造的数字以"待验证"的身份留下来）。
     */
    static Hypothesis parseOne(String text, List<Finding> findings,
                               ActionabilityChecker.Context context) {
        Optional<String> numViolation =
                NumberWhitelist.violation(text, findings, STRUCTURAL_NUMBERS);
        if (numViolation.isPresent()) {
            return Hypothesis.rejected(text, numViolation.get());
        }

        String actViolation = ActionabilityChecker.check(text, context);
        if (actViolation != null) {
            return Hypothesis.rejected(text, actViolation);
        }

        // 模型自己声明证据不足时按 INSUFFICIENT 记（它在输出里明说）
        Hypothesis.Tier tier = declaresInsufficient(text)
                ? Hypothesis.Tier.INSUFFICIENT
                : Hypothesis.Tier.SUPPORTED;

        return new Hypothesis(text, tier,
                findings.stream().map(Finding::statement).limit(3).toList(), null);
    }

    private static boolean declaresInsufficient(String text) {
        return text.contains("证据不足") || text.contains("无法确定")
                || text.contains("信息不足") || text.contains("不足以判断");
    }
}
