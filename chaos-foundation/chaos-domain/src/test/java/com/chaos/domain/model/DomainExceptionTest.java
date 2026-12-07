package com.chaos.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.chaos.core.exception.CommonErrorCode;
import org.junit.jupiter.api.Test;

/**
 * {@link DomainException} 单元测试。
 */
class DomainExceptionTest {

    @Test
    void shouldPreserveErrorCodeMessageAndCause() {
        DomainException defaultCode = new DomainException("invalid invariant");
        assertEquals(CommonErrorCode.BAD_REQUEST, defaultCode.errorCode());
        assertEquals("invalid invariant", defaultCode.getMessage());

        DomainException codeOnly = new DomainException(CommonErrorCode.CONFLICT);
        assertEquals(CommonErrorCode.CONFLICT, codeOnly.errorCode());

        IllegalStateException cause = new IllegalStateException("root");
        DomainException withCause = new DomainException(CommonErrorCode.FORBIDDEN, "denied", cause);
        assertEquals(CommonErrorCode.FORBIDDEN, withCause.errorCode());
        assertEquals("denied", withCause.getMessage());
        assertSame(cause, withCause.getCause());
    }

    /**
     * 回归保护：携带自定义错误码的领域异常曾被当作内部故障返回 500 并隐藏消息。
     */
    @Test
    void customErrorCodeShouldStillBeTreatedAsBusinessRejection() {
        com.chaos.core.exception.ErrorCode amountInvalid = new com.chaos.core.exception.ErrorCode() {
            @Override
            public String code() {
                return "ORDER_AMOUNT_INVALID";
            }

            @Override
            public String message() {
                return "order amount invalid";
            }
        };
        DomainException exception = new DomainException(amountInvalid, "金额必须大于 0");

        org.junit.jupiter.api.Assertions.assertInstanceOf(com.chaos.core.exception.BizException.class, exception);
        assertEquals(400, com.chaos.core.exception.ErrorCodeConventions.httpStatus(
                exception.errorCode().code(), exception instanceof com.chaos.core.exception.BizException));
    }
}
