package com.chaos.examples.crm.ticket.service;

import com.chaos.examples.crm.ticket.model.dto.CreateTicketDTO;
import com.chaos.examples.crm.ticket.model.vo.AfterSaleTicketVO;

/**
 * 售后工单业务服务接口（LAYERED 架构 Service 层）。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface AfterSaleTicketService {

    /**
     * 提交售后工单：先在本地事务外核验远程订单，再在同一本地事务中校验客户档案、落库工单并发放关怀积分。
     *
     * @param dto 创建工单入参 DTO
     * @return 新建售后工单 VO
     */
    AfterSaleTicketVO createTicket(CreateTicketDTO dto);
}
