package com.chaos.examples.crm.ticket.model.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * 创建售后工单入参 DTO。
 *
 * @param ticketNo 工单编号
 * @param customerId 客户主键
 * @param orderNo 关联外部订单编号
 * @param issueSummary 问题描述
 * @param carePoints 售后关怀补偿积分（0 表示不发放补偿积分）
 * @author Michael
 * @since 1.0.0
 */
public record CreateTicketDTO(
        @NotBlank(message = "工单编号不能为空")
        String ticketNo,
        @NotNull(message = "客户主键不能为空")
        @Positive(message = "客户主键必须为正数")
        Long customerId,
        @NotBlank(message = "关联订单号不能为空")
        String orderNo,
        @NotBlank(message = "问题描述不能为空")
        String issueSummary,
        @Min(value = 0, message = "关怀积分不能为负数")
        int carePoints
) {
}
