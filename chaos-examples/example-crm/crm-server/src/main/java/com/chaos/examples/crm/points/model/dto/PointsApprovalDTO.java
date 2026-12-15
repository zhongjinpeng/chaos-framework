package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 审批操作（领取或办理）。
 *
 * @param taskId 任务 ID
 * @param requestId 积分发放申请 ID（待办中的 {@code requestId}），用于校验任务归属与禁止审批自己的申请
 * @param version 页面上的任务版本，防止基于过期数据操作
 * @param action 办理操作：approve / reject（领取时忽略）
 * @param comment 审批意见
 * @author Michael
 * @since 1.0.0
 */
public record PointsApprovalDTO(
        @NotBlank(message = "任务 ID 不能为空")
        String taskId,
        @NotNull(message = "申请 ID 不能为空")
        @Positive(message = "申请 ID 必须为正数")
        Long requestId,
        long version,
        String action,
        String comment) {
}
