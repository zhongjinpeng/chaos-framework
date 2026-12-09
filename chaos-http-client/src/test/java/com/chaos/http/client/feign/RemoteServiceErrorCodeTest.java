package com.chaos.http.client.feign;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.exception.ErrorCodeConventions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link RemoteServiceErrorCode} 单元测试：远端没有返回错误码或消息时使用兜底值，按值比较。
 *
 * @author Michael
 * @since 1.0.0
 */
class RemoteServiceErrorCodeTest {

    @Test
    void blankValuesShouldFallBackToInternalError() {
        RemoteServiceErrorCode fromNull = new RemoteServiceErrorCode(null, null);
        RemoteServiceErrorCode fromBlank = new RemoteServiceErrorCode(" ", "");

        assertThat(fromNull.code()).isEqualTo("COMMON_INTERNAL_ERROR");
        assertThat(fromNull.message()).isEqualTo("remote service error");
        assertThat(fromNull.messageKey()).isEmpty();
        assertThat(fromBlank).isEqualTo(fromNull).hasSameHashCodeAs(fromNull);
    }

    @Test
    void equalityShouldCompareCodeAndMessage() {
        RemoteServiceErrorCode code = new RemoteServiceErrorCode("ORDER_NOT_FOUND", "订单不存在");

        assertThat(code).isEqualTo(code)
                .isEqualTo(new RemoteServiceErrorCode("ORDER_NOT_FOUND", "订单不存在"))
                .isNotEqualTo(new RemoteServiceErrorCode("ORDER_NOT_FOUND", "other"))
                .isNotEqualTo(new RemoteServiceErrorCode("ORDER_CONFLICT", "订单不存在"))
                .isNotEqualTo("ORDER_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "COMMON_UNAUTHORIZED", "COMMON_FORBIDDEN", "ORDER_FORBIDDEN", "AUTH_INVALID_TOKEN", "401", "403"})
    void downstreamAuthFailuresShouldSurfaceAsBadGateway(String remote) {
        RemoteServiceErrorCode code = new RemoteServiceErrorCode(remote, "token expired");

        assertThat(code.authFailureMasked()).isTrue();
        assertThat(code.code()).isEqualTo("COMMON_BAD_GATEWAY");
        assertThat(code.message()).isNotEqualTo("token expired");
        assertThat(code.messageKey()).isEqualTo("chaos.error.common.bad-gateway");
        assertThat(code.remoteCode()).isEqualTo(remote);
        assertThat(code.remoteMessage()).isEqualTo("token expired");
        assertThat(code.toString()).contains(remote);
        assertThat(ErrorCodeConventions.httpStatus(code.code(), true)).isEqualTo(502);
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMMON_BAD_REQUEST", "ORDER_NOT_FOUND", "ORDER_CONFLICT", "ORDER_AMOUNT_INVALID", "404"})
    void otherDownstreamErrorsShouldPassThrough(String remote) {
        RemoteServiceErrorCode code = new RemoteServiceErrorCode(remote, "rejected");

        assertThat(code.authFailureMasked()).isFalse();
        assertThat(code.code()).isEqualTo(remote);
        assertThat(code.message()).isEqualTo("rejected");
        assertThat(code.messageKey()).isEmpty();
    }
}
