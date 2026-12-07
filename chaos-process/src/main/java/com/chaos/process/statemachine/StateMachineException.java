package com.chaos.process.statemachine;

import com.chaos.core.exception.BizException;

/**
 * 状态机执行失败异常。
 *
 * <p>属于业务拒绝（{@link BizException}）：当前状态不允许该事件返回 409，前置条件不满足返回 400，
 * 不会被当作系统故障计入 5xx。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class StateMachineException extends BizException {

    /**
     * 使用稳定错误码和业务上下文创建异常。
     *
     * @param errorCode 状态机错误码
     * @param message 返回给调用方的提示，包含状态和事件
     */
    public StateMachineException(StateMachineErrorCode errorCode, String message) {
        super(errorCode, message);
    }
}
