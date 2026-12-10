package com.chaos.examples.crm.assistant.model.vo;

/**
 * 助手创建售后工单的结果。
 *
 * @param ticketNo 工单编号
 * @param status 工单状态
 * @author Michael
 * @since 4.1.0
 */
public record TicketCreatedVO(String ticketNo, String status) {
}
