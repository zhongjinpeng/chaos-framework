package com.chaos.core.sensitive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

/**
 * {@link SensitiveStrategy} 与 {@link SensitiveMasker} 数据脱敏单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SensitiveMaskerTest {

    @Test
    void shouldMaskCommonPiiFieldsAccurately() {
        assertEquals("138****8000", SensitiveStrategy.MOBILE.mask("13800138000"));
        assertEquals("110***********123X", SensitiveStrategy.ID_CARD.mask("11010119900307123X"));
        assertEquals("m***@chaos.io", SensitiveStrategy.EMAIL.mask("michael@chaos.io"));
        assertEquals("6222********8888", SensitiveStrategy.BANK_CARD.mask("6222021234568888"));
        assertEquals("张*", SensitiveStrategy.NAME.mask("张三"));
        assertEquals("欧**阳", SensitiveStrategy.NAME.mask("欧阳锋阳"));
        assertEquals("******", SensitiveStrategy.SECRET.mask("s3cr3t-token-value"));
    }

    @Test
    void shouldMaskSecretsAndPhonesInsideLogText() {
        String raw = "login user mobile=13912345678 idCard=310101199201018888 password=MyPlainPassword123";
        String masked = SensitiveMasker.maskLogText(raw);
        assertFalse(masked.contains("MyPlainPassword123"));
        assertFalse(masked.contains("13912345678"));
        assertFalse(masked.contains("310101199201018888"));
    }
}
