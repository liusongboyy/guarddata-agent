package com.liusongboyy.guarddata.engine.datasource;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 数据源密码加解密。
 *
 * <p>这几条断言锁住的是「密钥必须存在」与「篡改必须被发现」——
 * 两者都是"出问题时不会报错、只会静默降级"的那类。
 */
class PasswordCipherTest {

    private static final String SECRET = "a-test-secret-with-enough-length";

    @Test
    void 加密后能解回原文() {
        PasswordCipher c = new PasswordCipher(SECRET);
        assertEquals("root", c.decrypt(c.encrypt("root")));
    }

    @Test
    void 相同明文两次加密得到不同密文() {
        // IV 必须每次随机。固定 IV 在 GCM 下会泄露明文异或值，不是风格问题
        PasswordCipher c = new PasswordCipher(SECRET);
        assertNotEquals(c.encrypt("root"), c.encrypt("root"));
    }

    @Test
    void 密钥不一致时解密失败而不是返回乱码() {
        // 返回乱码会让调用方拿它去连库，报"认证失败"，
        // 而真实原因是密钥配错了
        String enc = new PasswordCipher(SECRET).encrypt("root");
        PasswordCipher other = new PasswordCipher("a-different-secret-value-here");
        assertThrows(IllegalStateException.class, () -> other.decrypt(enc));
    }

    @Test
    void 密文被篡改时解密失败() {
        PasswordCipher c = new PasswordCipher(SECRET);
        String enc = c.encrypt("root");
        // 改最后一个字符（GCM tag 的末位）
        char last = enc.charAt(enc.length() - 1);
        String tampered = enc.substring(0, enc.length() - 1) + (last == 'A' ? 'B' : 'A');
        assertThrows(IllegalStateException.class, () -> c.decrypt(tampered));
    }

    @Test
    void 密钥缺失时构造失败() {
        // 共用默认密钥等于任何人都能解密。所以宁可启动失败
        assertThrows(IllegalStateException.class, () -> new PasswordCipher(null));
        assertThrows(IllegalStateException.class, () -> new PasswordCipher(""));
        assertThrows(IllegalStateException.class, () -> new PasswordCipher("   "));
    }

    @Test
    void null与空串原样返回() {
        PasswordCipher c = new PasswordCipher(SECRET);
        assertNull(c.encrypt(null));
        assertNull(c.decrypt(null));
        assertNull(c.decrypt(""));
    }
}
