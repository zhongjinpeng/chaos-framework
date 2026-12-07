package com.chaos.web.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.ErrorCode;
import com.chaos.web.result.Result;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ResponseEntity;

/**
 * Servlet 栈业务错误码的 HTTP 状态测试。
 *
 * <p>回归保护：未注册 {@link ErrorCodeHttpStatusMapper} 时，业务错误码曾一律返回 500，
 * 导致“订单不存在”等业务拒绝被网关计为故障、触发告警，且 5xx 响应隐藏了业务提示。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
class BusinessErrorCodeStatusTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "ORDER_NOT_FOUND, 404",
            "ORDER_STATE_CONFLICT, 409",
            "ORDER_FORBIDDEN, 403",
            "ORDER_AMOUNT_INVALID, 400",
            "PAYMENT_UNAVAILABLE, 503"
    })
    void businessExceptionShouldMapBySemanticSuffix(String code, int expected) {
        ResponseEntity<Result<Void>> response = handler.handleChaosException(new BizException(errorCode(code)));

        assertThat(response.getStatusCode().value()).isEqualTo(expected);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo(code);
    }

    @ParameterizedTest
    @CsvSource({"ORDER_NOT_FOUND"})
    void clientErrorShouldKeepBusinessMessage(String code) {
        ResponseEntity<Result<Void>> response = handler.handleChaosException(
                new BizException(errorCode(code), "订单不存在: A-1"));

        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().message()).isEqualTo("订单不存在: A-1");
    }

    @ParameterizedTest
    @CsvSource({"ORDER_AMOUNT_INVALID"})
    void nonBusinessExceptionWithoutSuffixShouldStayServerError(String code) {
        ResponseEntity<Result<Void>> response = handler.handleChaosException(new ChaosException(errorCode(code)));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
    }

    @org.junit.jupiter.api.Test
    void importRejectionShouldReturnBadRequestWithUserMessage() {
        var rejection = new com.chaos.core.importing.ImportRejectedException(
                com.chaos.core.importing.ImportRejectedException.Reason.ROW_LIMIT_EXCEEDED, "rows=12000", 5000);

        ResponseEntity<Result<Void>> response = handler.handleChaosException(rejection);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().code()).isEqualTo("IMPORT_ROW_LIMIT_EXCEEDED");
        assertThat(response.getBody().message()).contains("5000").doesNotContain("rows=12000");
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
