package com.chaos.examples.crm.points.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.util.List;

/**
 * 大额积分发放申请。
 *
 * @param customerId 客户主键
 * @param points 积分，超过 5000 走总监会签
 * @param reason 事由
 * @param refBizNo 关联业务单号
 * @param directors 会签总监的用户 ID（积分超过 5000 时必填）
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
        String refBizNo,
        List<String> directors) {
}
