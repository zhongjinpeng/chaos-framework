package com.chaos.process;

import com.chaos.core.annotation.Beta;

/**
 * 用户任务超时后的自动处置动作。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public enum ProcessTimeoutAction {

    /**
     * 仅标记超时并发布 {@code ProcessTaskOverdueEvent}（默认行为）。
     */
    NOTIFY_ONLY,

    /**
     * 超时后自动取消整个流程实例。
     */
    AUTO_CANCEL,

    /**
     * 超时后按预设事件自动完成当前任务并推进流程。
     */
    AUTO_COMPLETE,

    /**
     * 超时后自动转交给预设的目标处理人。
     */
    AUTO_TRANSFER
}
