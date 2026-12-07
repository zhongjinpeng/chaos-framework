package com.chaos.examples.crm.ticket.model.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 售后工单视图对象（VO）。
 *
 * @param id 工单主键
 * @param ticketNo 工单编号
 * @param customerId 客户主键
 * @param customerName 客户姓名
 * @param orderNo 核验通过的远程订单号
 * @param orderAmount 远程订单实付金额
 * @param carePoints 本单发放关怀积分
 * @param currentTotalPoints 发放后客户最新总积分
 * @param status 工单状态
 * @param createdAt 创建时间
 * @author Michael
 * @since 1.0.0
 */
public record AfterSaleTicketVO(
        Long id,
        String ticketNo,
        Long customerId,
        String customerName,
        String orderNo,
        BigDecimal orderAmount,
        int carePoints,
        int currentTotalPoints,
        String status,
        LocalDateTime createdAt
) {
}
