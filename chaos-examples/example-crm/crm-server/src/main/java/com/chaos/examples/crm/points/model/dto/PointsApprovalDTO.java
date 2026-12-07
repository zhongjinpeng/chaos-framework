package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 审批操作（领取或办理）。
 *
 * @param taskId 任务 ID
 * @param version 页面上的任务版本，防止基于过期数据操作
 * @param action 办理操作：approve / reject（领取时忽略）
 * @param comment 审批意见
 * @author Michael
 * @since 1.0.0
 */
public record PointsApprovalDTO(
        @NotBlank(message = "任务 ID 不能为空")
        String taskId,
        long version,
        String action,
        String comment) {
}
