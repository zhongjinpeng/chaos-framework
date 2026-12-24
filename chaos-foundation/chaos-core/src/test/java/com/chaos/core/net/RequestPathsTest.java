package com.chaos.core.net;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link RequestPaths} 路径歧义判断测试。
 *
 * @author Michael
 * @since 4.4.0
 */
class RequestPathsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "/actuator/health/..;/../api/orders", "/a;b/c", "/a\\b", "/a/%2e%2e/b", "/a/%2E/b", "/a%2fb",
            "/a%5cb", "/a%252e", "/a%3bb", "/a%00", "/a/../b", "/a/./b", "/.."})
    void ambiguousRawPaths(String rawPath) {
        assertTrue(RequestPaths.isAmbiguousRaw(rawPath));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/a//b", "/a/../b", "/a/./b", "/a\\b", "/a;x=1/b", "//"})
    void ambiguousDecodedPaths(String path) {
        assertTrue(RequestPaths.isAmbiguousDecoded(path));
    }

    @Test
    void ordinaryPathsAreNotAmbiguous() {
        assertFalse(RequestPaths.isAmbiguous("/actuator/health", "/actuator/health"));
        // 文件名里的连续点不是路径穿越。
        assertFalse(RequestPaths.isAmbiguous("/files/report..v2.pdf", "/files/report..v2.pdf"));
        assertFalse(RequestPaths.isAmbiguous("/api/%E4%B8%AD", "/api/中"));
        assertFalse(RequestPaths.isAmbiguous("/", "/"));
    }

    @Test
    void nullPathsAreAmbiguous() {
        assertTrue(RequestPaths.isAmbiguousRaw(null));
        assertTrue(RequestPaths.isAmbiguousDecoded(null));
        assertFalse(RequestPaths.hasDotSegment(null));
    }
}
