package com.chaos.core.xss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link XssSanitizer} 单元测试。
 */
class XssSanitizerTest {

    @Test
    void shouldEscapeHtmlSpecialCharacters() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;O&#x27;Brien &amp; co&lt;/a&gt;",
                XssSanitizer.escape("<a href=\"x\">O'Brien & co</a>"));
        assertNull(XssSanitizer.escape(null));
        assertEquals("  ", XssSanitizer.escape("  "));
    }

    @Test
    void shouldDetectMarkupAfterNormalization() {
        assertTrue(XssSanitizer.containsMarkup("<svg/onload=alert(1)>"));
        assertTrue(XssSanitizer.containsMarkup("x onmouseover = alert(1)"));
        assertTrue(XssSanitizer.containsMarkup("&#x6A;avascript:alert(1)"));
        assertTrue(XssSanitizer.containsMarkup("jav\u0000ascript:alert(1)"));
        assertFalse(XssSanitizer.containsMarkup("x<3 and 1 < 2"));
        assertFalse(XssSanitizer.containsMarkup("a<b"));
        assertFalse(XssSanitizer.containsMarkup("x</y"));
        assertFalse(XssSanitizer.containsMarkup("price<100&qty>2"));
        assertTrue(XssSanitizer.containsMarkup("<script>alert(1)</script>"));
        assertTrue(XssSanitizer.containsMarkup("<IMG\tSRC=x>"));
        assertTrue(XssSanitizer.containsMarkup("x</title><b>"));
        assertTrue(XssSanitizer.containsMarkup("<!--x-->"));
        assertTrue(XssSanitizer.containsMarkup("&lt;iframe src=//evil&gt;"));
        assertFalse(XssSanitizer.containsMarkup("O'Brien & co"));
        assertFalse(XssSanitizer.containsMarkup(null));
    }

    @Test
    void shouldKeepProtocolHeadersRaw() {
        assertTrue(XssSanitizer.isRawHeader("Authorization"));
        assertFalse(XssSanitizer.isRawHeader("X-Custom"));
    }
}
