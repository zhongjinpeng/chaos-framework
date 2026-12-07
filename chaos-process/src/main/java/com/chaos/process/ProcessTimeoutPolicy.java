package com.chaos.process;

import com.chaos.core.annotation.Beta;
import java.util.Objects;

/**
 * 用户任务超时处置策略配置。
 *
 * @param action 超时动作，默认 {@link ProcessTimeoutAction#NOTIFY_ONLY}
 * @param completionEvent {@link ProcessTimeoutAction#AUTO_COMPLETE} 时使用的完成事件名
 * @param targetUserId {@link ProcessTimeoutAction#AUTO_TRANSFER} 时转交的目标用户 ID
 * @param reason 自动处置记录在历史中的备注或取消原因，可为 {@code null}
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessTimeoutPolicy(
        ProcessTimeoutAction action,
        String completionEvent,
        String targetUserId,
        String reason
) {

    /**
     * 校验策略参数完整性。
     */
    public ProcessTimeoutPolicy {
        action = Objects.requireNonNullElse(action, ProcessTimeoutAction.NOTIFY_ONLY);
        if (action == ProcessTimeoutAction.AUTO_COMPLETE
                && (completionEvent == null || completionEvent.isBlank())) {
            throw new IllegalArgumentException("completionEvent must not be blank for AUTO_COMPLETE timeout policy");
        }
        if (action == ProcessTimeoutAction.AUTO_TRANSFER
                && (targetUserId == null || targetUserId.isBlank())) {
            throw new IllegalArgumentException("targetUserId must not be blank for AUTO_TRANSFER timeout policy");
        }
    }

    /**
     * 仅标记并发出超时事件。
     *
     * @return 默认策略
     */
    public static ProcessTimeoutPolicy notifyOnly() {
        return new ProcessTimeoutPolicy(ProcessTimeoutAction.NOTIFY_ONLY, null, null, null);
    }

    /**
     * 超时自动取消流程。
     *
     * @param reason 取消原因，可为 {@code null}
     * @return 自动取消策略
     */
    public static ProcessTimeoutPolicy autoCancel(String reason) {
        return new ProcessTimeoutPolicy(ProcessTimeoutAction.AUTO_CANCEL, null, null, reason);
    }

    /**
     * 超时按指定事件自动通过/完成任务。
     *
     * @param completionEvent 流转出线事件名
     * @param reason 备注说明，可为 {@code null}
     * @return 自动完成策略
     */
    public static ProcessTimeoutPolicy autoComplete(String completionEvent, String reason) {
        return new ProcessTimeoutPolicy(ProcessTimeoutAction.AUTO_COMPLETE, completionEvent, null, reason);
    }

    /**
     * 超时自动转交指定处理人。
     *
     * @param targetUserId 目标处理人用户 ID
     * @param reason 备注说明，可为 {@code null}
     * @return 自动转交策略
     */
    public static ProcessTimeoutPolicy autoTransfer(String targetUserId, String reason) {
        return new ProcessTimeoutPolicy(ProcessTimeoutAction.AUTO_TRANSFER, null, targetUserId, reason);
    }
}
