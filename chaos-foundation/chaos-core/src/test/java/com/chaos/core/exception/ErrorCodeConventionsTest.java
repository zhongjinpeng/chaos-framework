package com.chaos.core.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link ErrorCodeConventions} 错误码到 HTTP 状态的约定测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ErrorCodeConventionsTest {

    @ParameterizedTest(name = "{0} (business={1}) -> {2}")
    @CsvSource({
            // 语义后缀
            "ORDER_NOT_FOUND, true, 404",
            "ORDER_FORBIDDEN, true, 403",
            "ORDER_STATE_CONFLICT, true, 409",
            "ORDER_NO_DUPLICATE, true, 409",
            "ORDER_DUPLICATE_SUBMIT, true, 409",
            "AUTH_INVALID_TOKEN, true, 401",
            "SMS_RATE_LIMITED, true, 429",
            "PAYMENT_UNAVAILABLE, true, 503",
            "PAYMENT_TIMEOUT, true, 503",
            "LEDGER_INTERNAL_ERROR, true, 500",
            // 无匹配后缀：业务拒绝为 400，非业务异常为 500
            "ORDER_AMOUNT_INVALID, true, 400",
            "ORDER_AMOUNT_INVALID, false, 500",
            // 内置码使用显式映射，不受后缀推断影响
            "COMMON_TOO_MANY_REQUESTS, true, 429",
            "COMMON_INTERNAL_ERROR, true, 500",
            "COMMON_IDEMPOTENT_REJECTED, true, 409",
            "COMMON_IDEMPOTENT_PAYLOAD_MISMATCH, true, 422",
            "COMMON_BAD_GATEWAY, true, 502",
            // 历史数字码按数值返回，范围外为 500
            "404, true, 404",
            "422, true, 422",
            "200, true, 500",
            "40400, true, 500"
    })
    void shouldResolveHttpStatusByConvention(String code, boolean business, int expected) {
        assertEquals(expected, ErrorCodeConventions.httpStatus(code, business));
    }

    @ParameterizedTest
    @CsvSource({"ORDER_AMOUNT_INVALID, 0", "ORDER_NOT_FOUND, 404"})
    void statusBySuffixShouldReturnZeroWithoutKnownSuffix(String code, int expected) {
        assertEquals(expected, ErrorCodeConventions.statusBySuffix(code));
    }

    @ParameterizedTest(name = "{0} -> {3}")
    @CsvSource({
            "404, NOT_FOUND, Not Found, COMMON_NOT_FOUND",
            "405, METHOD_NOT_ALLOWED, Method Not Allowed, COMMON_METHOD_NOT_ALLOWED",
            "415, UNSUPPORTED_MEDIA_TYPE, Unsupported Media Type, COMMON_UNSUPPORTED_MEDIA_TYPE",
            "410, GONE, Gone, COMMON_GONE",
            "413, CONTENT_TOO_LARGE, Content Too Large, COMMON_PAYLOAD_TOO_LARGE",
            "413, PAYLOAD_TOO_LARGE, Payload Too Large, COMMON_PAYLOAD_TOO_LARGE",
            "422, UNPROCESSABLE_CONTENT, Unprocessable Content, COMMON_UNPROCESSABLE_ENTITY",
            "499, , , COMMON_HTTP_ERROR",
            "502, BAD_GATEWAY, Bad Gateway, COMMON_INTERNAL_ERROR"
    })
    void forHttpStatusShouldMatchAcrossStacks(int status, String name, String reason, String expectedCode) {
        assertEquals(expectedCode, ErrorCodeConventions.forHttpStatus(status, name, reason).code());
    }
}
