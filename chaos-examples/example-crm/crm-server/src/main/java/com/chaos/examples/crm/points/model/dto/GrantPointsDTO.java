package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 发放客户积分入参 DTO。
 *
 * @param tenantId 租户标识
 * @param customerId 客户主键
 * @param points 发放积分值
 * @param reason 发放事由
 * @param refBizNo 关联业务单号（如注册编码或售后工单号）
 * @author Michael
 * @since 1.0.0
 */
public record GrantPointsDTO(
        String tenantId,
        @NotNull(message = "客户主键不能为空")
        @Positive(message = "客户主键必须为正数")
        Long customerId,
        @Positive(message = "发放积分必须大于 0")
        int points,
        @NotBlank(message = "发放事由不能为空")
        String reason,
        @NotBlank(message = "关联业务单号不能为空")
        String refBizNo
) {
}
