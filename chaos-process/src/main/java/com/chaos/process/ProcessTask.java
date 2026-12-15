package com.chaos.process;

import java.time.Instant;
import java.util.Set;

/**
 * 流程任务（待办）快照。
 *
 * @param id 任务 ID
 * @param processInstanceId 所属实例
 * @param nodeKey 节点
 * @param tenantId 租户
 * @param processCode 流程编码
 * @param businessType 业务类型
 * @param businessId 业务单据 ID
 * @param status 状态
 * @param assigneeId 办理人（已领取或会签直接指派）
 * @param ownerId 委派人：委派期间为原办理人，被委派人处理后任务回到委派人；未委派时为 {@code null}
 * @param candidateUserIds 候选用户
 * @param candidateRoleCodes 候选角色
 * @param groupId 会签分组：同一次会签激活创建的任务共享该值；单人任务为 {@code null}
 * @param claimExpiresAt 领取租约到期时间
 * @param dueAt 办理时限
 * @param overdue 是否已超时（超时事件只发一次）
 * @param createdAt 创建时间
 * @param completedAt 办理时间
 * @param completionEvent 办理时的操作
 * @param comment 办理意见
 * @param version 版本号
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTask(
        String id,
        String processInstanceId,
        String nodeKey,
        String tenantId,
        String processCode,
        String businessType,
        String businessId,
        ProcessTaskStatus status,
        String assigneeId,
        String ownerId,
        Set<String> candidateUserIds,
        Set<String> candidateRoleCodes,
        String groupId,
        Instant claimExpiresAt,
        Instant dueAt,
        boolean overdue,
        Instant createdAt,
        Instant completedAt,
        String completionEvent,
        String comment,
        long version) {

    /**
     * 复制集合并校验版本。
     */
    public ProcessTask {
        candidateUserIds = candidateUserIds == null ? Set.of() : Set.copyOf(candidateUserIds);
        candidateRoleCodes = candidateRoleCodes == null ? Set.of() : Set.copyOf(candidateRoleCodes);
        if (version < 0) {
            throw new IllegalArgumentException("Task version must not be negative");
        }
    }

    /**
     * 领取租约是否已过期。
     *
     * @param now 当前时间
     * @return 已领取且租约到期时返回 {@code true}
     */
    public boolean claimExpired(Instant now) {
        return status == ProcessTaskStatus.CLAIMED && claimExpiresAt != null && !claimExpiresAt.isAfter(now);
    }

    ProcessTask assign(ProcessTaskStatus newStatus, String newAssignee, String newOwner, Instant newClaimExpiresAt) {
        return new ProcessTask(id, processInstanceId, nodeKey, tenantId, processCode, businessType, businessId, newStatus,
                newAssignee, newOwner, candidateUserIds, candidateRoleCodes, groupId, newClaimExpiresAt, dueAt, overdue,
                createdAt, completedAt, completionEvent, comment, version + 1);
    }

    ProcessTask finish(ProcessTaskStatus newStatus, Instant at, String event, String newComment) {
        return new ProcessTask(id, processInstanceId, nodeKey, tenantId, processCode, businessType, businessId, newStatus,
                assigneeId, ownerId, candidateUserIds, candidateRoleCodes, groupId, null, dueAt, overdue, createdAt, at,
                event, newComment, version + 1);
    }

    /**
     * 超时自动转交：指派给新办理人，清除超时标记并按新的办理时限重新计时，使新办理人同样受超时策略约束。
     */
    ProcessTask transferOnTimeout(String newAssignee, Instant newClaimExpiresAt, Instant newDueAt) {
        return new ProcessTask(id, processInstanceId, nodeKey, tenantId, processCode, businessType, businessId,
                ProcessTaskStatus.CLAIMED, newAssignee, null, candidateUserIds, candidateRoleCodes, groupId,
                newClaimExpiresAt, newDueAt, false, createdAt, completedAt, completionEvent, comment, version + 1);
    }

    ProcessTask markOverdue() {
        return new ProcessTask(id, processInstanceId, nodeKey, tenantId, processCode, businessType, businessId, status,
                assigneeId, ownerId, candidateUserIds, candidateRoleCodes, groupId, claimExpiresAt, dueAt, true,
                createdAt, completedAt, completionEvent, comment, version + 1);
    }
}
