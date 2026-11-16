package com.liusongboyy.guarddata.service.incident;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 卡片从 findings JSON 里提取结论。
 *
 * <p>为什么单独测这个纯函数：它决定了**卡片上会出现什么**。
 * 多一条会让正文过长没人读完，少一条会让告警失去价值——
 * 而这两种失败都不会报错。
 */
@DisplayName("卡片 findings 提取")
class AlertDispatcherFindingsTest {

    private static String json(String... layersAndStatements) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < layersAndStatements.length; i += 2) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"layer\":\"").append(layersAndStatements[i])
                    .append("\",\"statement\":\"").append(layersAndStatements[i + 1])
                    .append("\",\"sourceRef\":\"sql\",\"evidence\":{}}");
        }
        return sb.append(']').toString();
    }

    @Test
    void L1优先于L2() {
        String j = json("L2", "维度结论", "L1", "数据层结论");
        List<String> out = AlertDispatcher.extractStatements(j, 1);
        assertEquals(List.of("数据层结论"), out,
                "L1 回答'是不是数据没进来'，最该先展示");
    }

    @Test
    void 最多取两条() {
        String j = json("L1", "a", "L2", "b", "L2", "c");
        assertEquals(2,
                AlertDispatcher.extractStatements(j, 2).size());
    }

    @Test
    void 空JSON返回空列表而不是抛异常() {
        assertEquals(List.of(), AlertDispatcher.extractStatements("", 2));
        assertEquals(List.of(), AlertDispatcher.extractStatements("[]", 2));
    }

    @Test
    void 转义字符被还原() {
        String j = "[{\"layer\":\"L1\",\"statement\":\"含 \\\"引号\\\" 与 \\n 换行\","
                + "\"sourceRef\":\"s\",\"evidence\":{}}]";
        List<String> out = AlertDispatcher.extractStatements(j, 1);
        assertEquals(1, out.size());
        assertTrue(out.get(0).contains("\"引号\""), out.get(0));
    }

    @Test
    void 只有结论文字不含evidence() {
        // evidence 留给详情页：卡片上塞一堆数字会让正文无法阅读
        String j = "[{\"layer\":\"L2\",\"statement\":\"华东解释了 82%\","
                + "\"sourceRef\":\"GROUP BY region\","
                + "\"evidence\":{\"EP\":\"0.816\",\"基期\":\"500\"}}]";
        List<String> out = AlertDispatcher.extractStatements(j, 2);
        assertEquals(List.of("华东解释了 82%"), out);
        assertFalse(out.get(0).contains("0.816"), "卡片不带 evidence");
    }
}
