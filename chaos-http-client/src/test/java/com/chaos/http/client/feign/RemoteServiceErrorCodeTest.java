package com.chaos.http.client.feign;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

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
}
