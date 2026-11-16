package com.liusongboyy.guarddata.engine.attribution;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条由代码算出的事实，带 evidence。归因阶梯的每一层产出一条。
 *
 * <h2>这不是"一段话"，是一条可核对的事实</h2>
 *
 * <p>需求 F5.5 / G2：每条 finding 必须带 evidence（参与计算的数字 +
 * 可追溯的 SQL 或记录 id）。模型只能引用这里出现过的数字与实体名——
 * 这是本产品唯一能防住幻觉的机制。
 *
 * <p>所以 {@code evidence} 不做成 {@code Map<String, Object>} 的随意容器：
 * 它就是一个数字表，键是人能看懂的标签。模型编不出一个不在这张表里的数字，
 * 而白名单校验（M4）能机械地比对。
 *
 * @param layer      哪一层产的：L1 / L2 / L3 / L4
 * @param statement  人话结论，**只含事实不含推测**
 * @param evidence   参与计算的数字，键是可读标签
 * @param sourceRef  可追溯的来源：SQL 或记录 id
 */
public record Finding(
        Layer layer,
        String statement,
        Map<String, Object> evidence,
        String sourceRef
) {

    /** 归因阶梯。 */
    public enum Layer {
        /** 数据层排查：行数/空值率/唯一值数/延迟是否也异常。 */
        L1,
        /** 维度下钻：Adtributor 单维度。 */
        L2,
        /** 交叉与时间定位。 */
        L3,
        /** 关联变更：结构变更、同表其他指标异常。 */
        L4
    }

    public Finding {
        if (layer == null) {
            throw new IllegalArgumentException("finding 必须标明来自哪一层");
        }
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("finding 必须有结论文字");
        }
        evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
    }

    /** 便捷构造。 */
    public static Finding of(Layer layer, String statement, String sourceRef) {
        return new Finding(layer, statement, Map.of(), sourceRef);
    }

    /** 带 evidence 的构造。 */
    public static Finding of(Layer layer, String statement,
                             Map<String, Object> evidence, String sourceRef) {
        return new Finding(layer, statement, evidence, sourceRef);
    }

    /** 用链式方式攒 evidence，避免调用点构造一堆临时 Map。 */
    public static Builder builder(Layer layer, String statement) {
        return new Builder(layer, statement);
    }

    /** evidence 构造器。 */
    public static final class Builder {
        private final Layer layer;
        private final String statement;
        private final Map<String, Object> evidence = new LinkedHashMap<>();
        private String sourceRef;

        private Builder(Layer layer, String statement) {
            this.layer = layer;
            this.statement = statement;
        }

        public Builder evidence(String key, Object value) {
            evidence.put(key, value);
            return this;
        }

        /** 批量合并。调用点已经攒好一个 Map 时用它，免得逐条搬。 */
        public Builder evidenceAll(Map<String, ?> values) {
            if (values != null) {
                evidence.putAll(values);
            }
            return this;
        }

        public Builder source(String ref) {
            this.sourceRef = ref;
            return this;
        }

        public Finding build() {
            return new Finding(layer, statement, evidence, sourceRef);
        }
    }

    /** 供卡片与详情页：一行展示。 */
    public String describe() {
        StringBuilder sb = new StringBuilder(layer.name()).append(" · ").append(statement);
        if (!evidence.isEmpty()) {
            sb.append("（");
            List<String> parts = evidence.entrySet().stream()
                    .map(e -> e.getKey() + "=" + e.getValue())
                    .toList();
            sb.append(String.join(", ", parts)).append("）");
        }
        return sb.toString();
    }
}
