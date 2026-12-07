package com.chaos.web.reactive.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ErrorCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

/**
 * WebFlux 栈业务错误码的 HTTP 状态测试，用例与 Servlet 栈 {@code BusinessErrorCodeStatusTest} 一致，
 * 保证同一错误码在两种技术栈返回相同状态。
 *
 * @author Michael
 * @since 1.0.0
 */
class ReactiveBusinessErrorCodeStatusTest {

    private final ReactiveGlobalExceptionHandler handler = new ReactiveGlobalExceptionHandler();

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "ORDER_NOT_FOUND, 404",
            "ORDER_STATE_CONFLICT, 409",
            "ORDER_FORBIDDEN, 403",
            "ORDER_AMOUNT_INVALID, 400",
            "PAYMENT_UNAVAILABLE, 503"
    })
    void businessExceptionShouldMapBySemanticSuffix(String code, int expected) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders/1").build());

        var response = handler.handleChaosException(new BizException(errorCode(code)), exchange).block();

        assertThat(response).isNotNull();
        assertThat(response.getStatusCode().value()).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void frameworkHttpErrorsShouldUseSameCodesAsServletStack() throws Exception {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.put("/api/orders/create").build());

        var methodNotAllowed = handler.handleException(
                new org.springframework.web.server.MethodNotAllowedException("PUT", java.util.Set.of(
                        org.springframework.http.HttpMethod.POST)), exchange).block();
        var unsupportedMedia = handler.handleException(
                new org.springframework.web.server.UnsupportedMediaTypeStatusException("text/xml"), exchange).block();

        assertThat(methodNotAllowed).isNotNull();
        assertThat(methodNotAllowed.getStatusCode().value()).isEqualTo(405);
        assertThat(methodNotAllowed.getBody().code()).isEqualTo("COMMON_METHOD_NOT_ALLOWED");
        assertThat(unsupportedMedia).isNotNull();
        assertThat(unsupportedMedia.getBody().code()).isEqualTo("COMMON_UNSUPPORTED_MEDIA_TYPE");
    }

    private static ErrorCode errorCode(String code) {
        return new ErrorCode() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public String message() {
                return code.toLowerCase();
            }
        };
    }
}
