package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * 大额积分发放申请。
 *
 * <p>不接受客户端指定审批人：会签总监由服务端 {@code PointsApproverService} 按租户确定，并排除申请人本人。</p>
 *
 * @param customerId 客户主键
 * @param points 积分，超过 5000 走总监会签
 * @param reason 事由
 * @param refBizNo 关联业务单号
 * @author Michael
 * @since 1.0.0
 */
public record PointsGrantRequestDTO(
        @Positive(message = "客户主键必须为正数")
        Long customerId,
        @Positive(message = "发放积分必须大于 0")
        int points,
        @NotBlank(message = "发放事由不能为空")
        String reason,
        @NotBlank(message = "关联业务单号不能为空")
        String refBizNo) {
}
