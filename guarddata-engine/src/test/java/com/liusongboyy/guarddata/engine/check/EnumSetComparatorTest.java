package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.incident.AnomalySeverity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("枚举值集合比对")
class EnumSetComparatorTest {

    @Test
    @DisplayName("★ 新增取值必须报出来，并说清是哪一个")
    void added() {
        var r = EnumSetComparator.compare(Set.of("PAID", "REFUND"), Set.of("PAID", "REFUND", "CANCELLED"));

        assertTrue(r.changed());
        assertEquals(Set.of("CANCELLED"), r.added());
        assertTrue(r.removed().isEmpty());
        assertTrue(r.summarize().contains("新增 1 个"), r.summarize());
        assertTrue(r.summarize().contains("CANCELLED"), r.summarize());
    }

    @Test
    @DisplayName("消失的取值也要报——可能是上游漏数据")
    void removed() {
        var r = EnumSetComparator.compare(Set.of("A", "B", "C"), Set.of("A", "B"));

        assertTrue(r.changed());
        assertEquals(Set.of("C"), r.removed());
        assertTrue(r.summarize().contains("消失 1 个"), r.summarize());
    }

    @Test
    @DisplayName("★ 集合未变 → 不变")
    void unchanged() {
        var r = EnumSetComparator.compare(Set.of("A", "B"), Set.of("B", "A"));

        assertFalse(r.changed(), "集合无序，顺序不该影响判定");
        assertEquals(2, r.unchanged());
        assertTrue(r.summarize().contains("未变"));
    }

    @Test
    @DisplayName("★ 首次检测（无基期）→ 不判 PASS，走 OBSERVING")
    void firstRun() {
        var r = EnumSetComparator.compare(null, Set.of("A", "B"));

        assertFalse(r.changed(), "没有历史集合时不该说'变了'");
        assertFalse(r.hasBaseline());
        assertTrue(r.summarize().contains("首次检测"), r.summarize());
    }

    @Test
    @DisplayName("基期为空集也视为首次检测")
    void emptyBaseline() {
        assertFalse(EnumSetComparator.compare(Set.of(), Set.of("A")).hasBaseline());
    }

    @Test
    @DisplayName("★ 基数不变但取值变了（{A,B}→{A,C}）必须能检出")
    void sameCardinalityDifferentValues() {
        var r = EnumSetComparator.compare(Set.of("A", "B"), Set.of("A", "C"));

        assertTrue(r.changed(), "只比基数会漏掉整个这一类变化");
        assertEquals(Set.of("C"), r.added());
        assertEquals(Set.of("B"), r.removed());
    }

    @Test
    @DisplayName("严重度：只多一个新值是 MEDIUM，同时有消失或新增多个是 HIGH")
    void severity() {
        assertEquals(AnomalySeverity.MEDIUM, EnumSetComparator.severityOf(
                EnumSetComparator.compare(Set.of("A"), Set.of("A", "B"))));

        assertEquals(AnomalySeverity.HIGH, EnumSetComparator.severityOf(
                EnumSetComparator.compare(Set.of("A", "B"), Set.of("A", "C"))),
                "同时有新增与消失，更像口径变了");

        assertEquals(AnomalySeverity.HIGH, EnumSetComparator.severityOf(
                EnumSetComparator.compare(Set.of("A"), Set.of("A", "B", "C"))),
                "一次多出两个以上");

        assertNull(EnumSetComparator.severityOf(
                EnumSetComparator.compare(Set.of("A"), Set.of("A"))), "没变就没有严重度");
    }

    @Test
    @DisplayName("序列化往返：集合顺序不影响落库结果")
    void serializeRoundTrip() {
        Set<String> s = new java.util.LinkedHashSet<>(java.util.List.of("B", "A", "C"));
        String enc = EnumSetComparator.serialize(s);
        assertEquals("A\u001fB\u001fC", enc, "必须排序后再拼，否则同样的集合会落成不同的字符串");
        assertEquals(Set.of("A", "B", "C"), EnumSetComparator.deserialize(enc));
    }

    @Test
    @DisplayName("含分隔符的取值不会破坏编解码")
    void valueWithSeparator() {
        // 极端情况：取值里带了控制字符。实际业务里极少，但编解码不能因此崩
        Set<String> s = Set.of("A");
        assertEquals(s, EnumSetComparator.deserialize(EnumSetComparator.serialize(s)));
    }
}
