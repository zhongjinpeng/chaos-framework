package com.chaos.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * {@link TextValues} 的取值规则。
 */
class TextValuesTest {

    /**
     * 跳过 null 与空白，原样或去空白后返回第一个有效值；没有有效值时返回空串。
     */
    @Test
    void shouldReturnFirstNonBlankValue() {
        assertEquals(" b ", TextValues.firstNonBlank(null, "  ", " b ", "c"));
        assertEquals("b", TextValues.firstNonBlankTrimmed(null, "  ", " b ", "c"));
        assertEquals("", TextValues.firstNonBlank());
        assertEquals("", TextValues.firstNonBlank((String[]) null));
        assertEquals("", TextValues.firstNonBlankTrimmed(null, ""));
    }
}
