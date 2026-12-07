package com.chaos.process;

import java.time.Instant;

/**
 * 流转历史记录：谁在什么时候对哪个节点做了什么。
 *
 * @param id 记录 ID
 * @param tenantId 租户
 * @param processInstanceId 实例
 * @param taskId 任务，实例级操作为 {@code null}
 * @param nodeKey 节点，实例级操作为 {@code null}
 * @param type 记录类型
 * @param operatorId 操作人，系统自动执行为 {@code null}
 * @param event 操作事件或网关分支
 * @param targetUserId 转办、委派的目标用户
 * @param comment 意见或原因
 * @param occurredAt 发生时间
 * @author Michael
 * @since 1.0.0
 */
public record ProcessActivity(
        String id,
        String tenantId,
        String processInstanceId,
        String taskId,
        String nodeKey,
        Type type,
        String operatorId,
        String event,
        String targetUserId,
        String comment,
        Instant occurredAt) {

    /**
     * 记录类型。
     */
    public enum Type {
        /** 发起流程。 */
        STARTED,
        /** 领取任务。 */
        CLAIMED,
        /** 办理任务。 */
        COMPLETED,
        /** 转办：任务交给另一人办理。 */
        TRANSFERRED,
        /** 委派：任务交给另一人处理后回到委派人。 */
        DELEGATED,
        /** 被委派人处理完成，任务回到委派人。 */
        RESOLVED,
        /** 会签结果确定后自动取消的任务。 */
        TASK_CANCELLED,
        /** 任务超过办理时限。 */
        OVERDUE,
        /** 服务任务执行。 */
        SERVICE_EXECUTED,
        /** 网关选择分支。 */
        BRANCH_SELECTED,
        /** 挂起。 */
        SUSPENDED,
        /** 恢复。 */
        RESUMED,
        /** 发起人撤回。 */
        WITHDRAWN,
        /** 管理员取消。 */
        CANCELLED,
        /** 到达结束节点。 */
        ENDED
    }
}
