package com.liusongboyy.guarddata.engine.check;

import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector.Change;
import com.liusongboyy.guarddata.engine.check.SchemaChangeDetector.Column;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 结构变更检测。
 *
 * <p>这一类判定的错误方向是**静默**：漏报一次删列，依赖它的检查会从
 * "正常"变成"一直 ERROR"，而那时没人知道是结构变了。
 */
@DisplayName("结构变更检测")
class SchemaChangeDetectorTest {

    private static Column c(String name, String type) {
        return new Column(name, type, true, false);
    }

    @Test
    @DisplayName("结构未变 → 空清单")
    void noChange() {
        List<Column> cols = List.of(c("id", "bigint"), c("amount", "decimal(12,2)"));
        assertEquals(List.of(), SchemaChangeDetector.detect(cols, cols));
    }

    @Test
    @DisplayName("★ 删列必须报，且带原类型")
    void dropped() {
        var before = List.of(c("id", "bigint"), c("pay_amount", "decimal(12,2)"));
        var after = List.of(c("id", "bigint"));
        var changes = SchemaChangeDetector.detect(before, after);

        assertEquals(1, changes.size());
        var ch = changes.get(0);
        assertEquals(Change.Kind.COLUMN_DROPPED, ch.kind());
        assertEquals("pay_amount", ch.column());
        assertEquals("decimal(12,2)", ch.before());
        assertTrue(ch.kind().breaksChecks(), "删列会让依赖它的检查永久 ERROR");
        assertTrue(ch.describe().contains("pay_amount"), ch.describe());
    }

    @Test
    @DisplayName("★ 类型变化必须报，精确到位数")
    void typeChanged() {
        var before = List.of(c("amount", "decimal(12,2)"));
        var after = List.of(c("amount", "decimal(12,4)"));

        var changes = SchemaChangeDetector.detect(before, after);
        assertEquals(1, changes.size());
        assertEquals(Change.Kind.TYPE_CHANGED, changes.get(0).kind());
        assertEquals("decimal(12,2)", changes.get(0).before());
        assertEquals("decimal(12,4)", changes.get(0).after());
    }

    @Test
    @DisplayName("类型比较忽略大小写与空白，但不忽略精度")
    void typeCompareNormalizesCaseOnly() {
        assertTrue(SchemaChangeDetector.typeEquals("VARCHAR(16)", "varchar(16)"));
        assertTrue(SchemaChangeDetector.typeEquals("DECIMAL(12, 2)", "decimal(12,2)"));
        assertFalse(SchemaChangeDetector.typeEquals("varchar(16)", "varchar(32)"),
                "宽度变化会让写入静默截断");
        assertFalse(SchemaChangeDetector.typeEquals("decimal(12,2)", "decimal(12,4)"));
    }

    @Test
    @DisplayName("★ 加列不能被报成一串顺序变化")
    void addedColumnDoesNotFloodOrderChanges() {
        var before = List.of(c("a", "int"), c("b", "int"), c("c", "int"));
        // 在中间插一列：b、c 的位置都后移了
        var after = List.of(c("a", "int"), c("x", "int"), c("b", "int"), c("c", "int"));

        var changes = SchemaChangeDetector.detect(before, after);

        assertEquals(1, changes.size(), "只该报一条 COLUMN_ADDED，实际：" + changes);
        assertEquals(Change.Kind.COLUMN_ADDED, changes.get(0).kind());
        assertEquals("x", changes.get(0).column());
    }

    @Test
    @DisplayName("真正的顺序变化只报第一条错位")
    void realOrderChange() {
        var before = List.of(c("a", "int"), c("b", "int"), c("c", "int"));
        var after = List.of(c("c", "int"), c("a", "int"), c("b", "int"));

        var changes = SchemaChangeDetector.detect(before, after);

        assertEquals(1, changes.size());
        assertEquals(Change.Kind.ORDER_CHANGED, changes.get(0).kind());
    }

    @Test
    @DisplayName("可空性变化要报：NOT NULL 加约束会让上游写入开始失败")
    void nullabilityChanged() {
        var before = List.of(new Column("amount", "decimal(12,2)", true, false));
        var after = List.of(new Column("amount", "decimal(12,2)", false, false));

        var changes = SchemaChangeDetector.detect(before, after);
        assertEquals(1, changes.size());
        assertEquals(Change.Kind.NULLABILITY_CHANGED, changes.get(0).kind());
        assertEquals("NULL", changes.get(0).before());
        assertEquals("NOT NULL", changes.get(0).after());
    }

    @Test
    @DisplayName("★ 首次检测（无基准）返回空，由调用方走 OBSERVING")
    void firstRunHasNoBaseline() {
        var after = List.of(c("a", "int"), c("b", "int"));
        assertEquals(List.of(), SchemaChangeDetector.detect(null, after));
        assertEquals(List.of(), SchemaChangeDetector.detect(List.of(), after));
    }

    @Test
    @DisplayName("多种变更可以同时报出")
    void multipleKinds() {
        var before = List.of(c("a", "int"), c("b", "varchar(16)"), c("gone", "text"));
        var after = List.of(c("a", "bigint"), c("b", "varchar(16)"), c("new_one", "int"));

        var changes = SchemaChangeDetector.detect(before, after);
        var kinds = changes.stream().map(Change::kind).toList();

        assertTrue(kinds.contains(Change.Kind.COLUMN_DROPPED), changes.toString());
        assertTrue(kinds.contains(Change.Kind.COLUMN_ADDED), changes.toString());
        assertTrue(kinds.contains(Change.Kind.TYPE_CHANGED), changes.toString());
    }
}
