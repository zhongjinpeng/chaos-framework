package com.chaos.tenant;

import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;

/**
 * 租户状态来源暂时不可用（例如 Redis 故障）且没有可沿用的最近一次已知状态。
 *
 * <p>与“租户不存在 / 状态未知”不同：这是基础设施故障。{@link TenantAccessValidator} 在 fail-closed 下把它转成
 * “不可用”决策，各过滤器据此返回 503 而不是 403，调用方可以重试，监控也能把故障和真实的租户拒绝区分开。
 * 直接调用 {@link TenantStatusProvider} 的代码若不捕获，统一异常处理会按
 * {@link CommonErrorCode#SERVICE_UNAVAILABLE} 返回 503。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class TenantStatusUnavailableException extends ChaosException {

    private static final long serialVersionUID = 1L;

    /**
     * 创建异常。
     *
     * @param message 故障描述，不回显给调用方
     * @param cause 原始异常
     */
    public TenantStatusUnavailableException(String message, Throwable cause) {
        super(CommonErrorCode.SERVICE_UNAVAILABLE, message, cause);
    }
}
