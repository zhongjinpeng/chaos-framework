package com.chaos.examples.crm.points.model.vo;

import java.time.Instant;

/**
 * 审批待办。
 *
 * @param taskId 任务 ID
 * @param version 任务版本
 * @param nodeKey 节点
 * @param requestId 积分发放申请 ID
 * @param status 任务状态
 * @param assigneeId 办理人
 * @param overdue 是否超时
 * @param createdAt 创建时间
 * @author Michael
 * @since 1.0.0
 */
public record PointsApprovalTaskVO(String taskId, long version, String nodeKey, String requestId, String status,
        String assigneeId, boolean overdue, Instant createdAt) {
}
