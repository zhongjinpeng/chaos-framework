package com.chaos.core.idempotent;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;

/**
 * 幂等校验拒绝异常。
 *
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentRejectedException extends BizException {

    /**
     * 创建幂等拒绝异常。
     */
    public IdempotentRejectedException() {
        super(CommonErrorCode.IDEMPOTENT_REJECTED);
    }
}
