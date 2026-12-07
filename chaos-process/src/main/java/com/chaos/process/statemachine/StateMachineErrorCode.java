package com.chaos.process.statemachine;

import com.chaos.core.exception.ErrorCode;

/**
 * 通用状态机错误码。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum StateMachineErrorCode implements ErrorCode {

    /** 当前状态没有配置目标事件，HTTP 409。 */
    STATE_TRANSITION_CONFLICT("当前状态不允许执行该操作"),
    /** 状态转换的业务前置条件未满足，HTTP 400。 */
    STATE_GUARD_REJECTED("状态转换前置条件未满足");

    private final String message;

    StateMachineErrorCode(String message) {
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String message() {
        return message;
    }
}
