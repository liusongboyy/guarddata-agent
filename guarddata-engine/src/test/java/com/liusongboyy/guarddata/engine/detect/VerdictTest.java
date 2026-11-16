package com.liusongboyy.guarddata.engine.detect;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 判定结果的展示语义。
 *
 * <p>为什么会给一个 record 写测试：{@link Verdict#describe()} 直接进告警卡片，
 * 而卡片上"是 z 触发的还是环比触发的"决定了用户信不信这条告警
 * （architecture §5.2 的 {@code triggeredBy} 说明）。
 */
@DisplayName("判定结果")
class VerdictTest {

    @Test
    void z类判定说明带出z值() {
        Verdict v = new Verdict(VerdictStatus.FAIL, -6.2, "z", -0.384,
                "z=6.20 超过阈值 3.00", Confidence.HIGH);
        String d = v.describe();
        assertTrue(d.startsWith("FAIL"), d);
        assertTrue(d.contains("z=6.20"), "用绝对值展示，方向由 deviation 表达：" + d);
        assertTrue(d.contains("超过阈值"), d);
    }

    @Test
    void 比率类判定说明带出百分比() {
        Verdict v = new Verdict(VerdictStatus.FAIL, -0.384, "ratio", -0.384,
                "相对上一期变化 -38.4%", Confidence.LOW);
        String d = v.describe();
        assertTrue(d.contains("-38.4%"), "业务方看不懂 z，但看得懂 -38.4%：" + d);
    }

    @Test
    void 空字段有安全默认值() {
        // 这些字段由算法填，但 CLI 回放与测试里可能漏填。
        // 漏填时给空串而不是 null，避免 describe() 出现 "null"
        Verdict v = new Verdict(VerdictStatus.PASS, 0, null, 0, null, null);
        assertNotNull(v.scoreKind());
        assertNotNull(v.triggeredBy());
        assertNotNull(v.confidence());
        assertFalse(v.describe().contains("null"), v.describe());
    }

    @Test
    void 状态必须显式给出() {
        assertThrows(IllegalArgumentException.class,
                () -> new Verdict(null, 0, "z", 0, "", Confidence.LOW));
    }
}
