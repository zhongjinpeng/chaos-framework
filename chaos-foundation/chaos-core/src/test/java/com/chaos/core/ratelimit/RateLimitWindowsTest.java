package com.chaos.core.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * 限流窗口解析与失败策略测试。
 */
class RateLimitWindowsTest {

    @Test
    void parsesShorthandAndIsoWindows() {
        assertEquals(Duration.ofSeconds(1), RateLimitWindows.parse(""));
        assertEquals(Duration.ofMillis(500), RateLimitWindows.parse("500ms"));
        assertEquals(Duration.ofSeconds(30), RateLimitWindows.parse("30s"));
        assertEquals(Duration.ofMinutes(5), RateLimitWindows.parse(" 5M "));
        assertEquals(Duration.ofHours(1), RateLimitWindows.parse("1h"));
        assertEquals(Duration.ofDays(1), RateLimitWindows.parse("1d"));
        assertEquals(Duration.ofMinutes(1), RateLimitWindows.parse("PT1M"));
    }

    @Test
    void rejectsUnknownOrOutOfRangeWindows() {
        assertThrows(IllegalArgumentException.class, () -> RateLimitWindows.parse("soon"));
        assertThrows(IllegalArgumentException.class, () -> RateLimitWindows.parse("5x"));
        assertThrows(IllegalArgumentException.class, () -> RateLimitWindows.parse("0s"));
        assertThrows(IllegalArgumentException.class, () -> RateLimitWindows.parse("2d"));
    }

    @Test
    void permitsFallBackFromWindowToPerSecondToDefault() {
        assertEquals(5, RateLimitWindows.effectivePermits(5, 20, 100));
        assertEquals(20, RateLimitWindows.effectivePermits(-1, 20, 100));
        assertEquals(100, RateLimitWindows.effectivePermits(0, 0, 100));
    }

    @Test
    void failurePolicyOverridesTheGlobalDefault() {
        assertTrue(RateLimitFailurePolicy.ALLOW.failOpen(false));
        assertFalse(RateLimitFailurePolicy.REJECT.failOpen(true));
        assertTrue(RateLimitFailurePolicy.DEFAULT.failOpen(true));
        assertFalse(RateLimitFailurePolicy.DEFAULT.failOpen(false));
    }
}
