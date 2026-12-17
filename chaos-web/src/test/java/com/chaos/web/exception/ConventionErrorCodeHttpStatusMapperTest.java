package com.chaos.web.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

/**
 * 约定错误码映射测试。
 */
class ConventionErrorCodeHttpStatusMapperTest {

    private final ConventionErrorCodeHttpStatusMapper mapper =
            new ConventionErrorCodeHttpStatusMapper(code -> code.startsWith("SVC_"));

    /**
     * 已知后缀映射为对应状态，未知业务码按 400 处理。
     */
    @Test
    void shouldMapKnownSuffixes() {
        assertEquals(HttpStatus.NOT_FOUND, mapper.resolve("SVC_ORDER_NOT_FOUND"));
        assertEquals(HttpStatus.FORBIDDEN, mapper.resolve("SVC_ORDER_FORBIDDEN"));
        assertEquals(HttpStatus.CONFLICT, mapper.resolve("SVC_ORDER_DUPLICATE"));
        assertEquals(HttpStatus.CONFLICT, mapper.resolve("SVC_ORDER_VERSION_CONFLICT"));
        assertEquals(HttpStatus.BAD_REQUEST, mapper.resolve("SVC_ORDER_INVALID"));
    }

    @ParameterizedTest
    @CsvSource({
            "SVC_ORDER_CONFLICT, CONFLICT",
            "SVC_ORDER_CONSTRAINT_CONFLICT, CONFLICT",
            "SVC_ORDER_CONCURRENT_MODIFICATION, CONFLICT",
            "SVC_DUPLICATE_NAME, CONFLICT",
            "SVC_UNAUTHORIZED, UNAUTHORIZED",
            "SVC_INVALID_TOKEN, UNAUTHORIZED",
            "SVC_RATE_LIMITED, TOO_MANY_REQUESTS",
            "SVC_UPSTREAM_UNAVAILABLE, SERVICE_UNAVAILABLE",
            "SVC_UPSTREAM_TIMEOUT, SERVICE_UNAVAILABLE"
    })
    void shouldMapAdditionalSuffixesAndPreserveLegacyConflicts(String code, HttpStatus expected) {
        assertEquals(expected, mapper.resolve(code));
    }

    /**
     * 其他服务的错误码不参与映射。
     */
    @Test
    void shouldIgnoreForeignCodes() {
        assertNull(mapper.resolve("OTHER_NOT_FOUND"));
        assertNull(mapper.resolve(null));
        assertNull(new ConventionErrorCodeHttpStatusMapper(null).resolve("SVC_NOT_FOUND"));
    }

    @Test
    void shouldApplyExactAndSuffixOverridesWithLongestSuffixPriority() {
        ConventionErrorCodeHttpStatusMapper custom = new ConventionErrorCodeHttpStatusMapper(
                java.util.Set.of("COMMON_", "RPT_"),
                java.util.Map.of("RPT_STAGE_FORBIDDEN", HttpStatus.CONFLICT),
                java.util.Map.of(
                        "_LIMIT_EXCEEDED", HttpStatus.valueOf(413),
                        "_UNAVAILABLE", HttpStatus.BAD_REQUEST,
                        "_CONFLICT", HttpStatus.BAD_REQUEST,
                        "_VERSION_CONFLICT", HttpStatus.CONFLICT),
                HttpStatus.BAD_REQUEST);

        assertEquals(HttpStatus.CONFLICT, custom.resolve("RPT_STAGE_FORBIDDEN"));
        assertEquals(HttpStatus.FORBIDDEN, custom.resolve("COMMON_TENANT_ACCESS_FORBIDDEN"));
        assertEquals(HttpStatus.valueOf(413), custom.resolve("RPT_FILE_LIMIT_EXCEEDED"));
        assertEquals(HttpStatus.BAD_REQUEST, custom.resolve("RPT_SOURCE_UNAVAILABLE"));
        assertEquals(HttpStatus.BAD_REQUEST, custom.resolve("RPT_OTHER_CONFLICT"));
        assertEquals(HttpStatus.CONFLICT, custom.resolve("RPT_RECORD_VERSION_CONFLICT"));
        assertEquals(HttpStatus.NOT_FOUND, custom.resolve("RPT_ITEM_NOT_FOUND"));
        assertNull(custom.resolve("FOREIGN_NOT_FOUND"));
    }
}
