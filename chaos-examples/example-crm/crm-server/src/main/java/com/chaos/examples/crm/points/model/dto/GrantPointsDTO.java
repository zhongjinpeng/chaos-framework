package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 发放客户积分入参 DTO。
 *
 * <p>不含租户字段：积分流水写入当前请求（或消息还原出的）租户，由 {@code PointsService} 从上下文读取，
 * 客户端无法指定其他租户。</p>
 *
 * @param customerId 客户主键
 * @param points 发放积分值
 * @param reason 发放事由
 * @param refBizNo 关联业务单号（如注册编码或售后工单号）
 * @author Michael
 * @since 1.0.0
 */
public record GrantPointsDTO(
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
