package com.chaos.examples.crm.points.model.vo;

/**
 * 积分发放申请。
 *
 * @param requestId 申请 ID
 * @param requestNo 申请单号（业务单号生成器生成，如 PG202612050001）
 * @param status 状态：PENDING / APPROVED / REJECTED / CANCELLED
 * @param processInstanceId 审批流程实例
 * @author Michael
 * @since 1.0.0
 */
public record PointsGrantRequestVO(Long requestId, String requestNo, String status, String processInstanceId) {
}
