package com.chaos.examples.crm.ticket.controller;

import com.chaos.examples.crm.ticket.model.dto.CreateTicketDTO;
import com.chaos.examples.crm.ticket.model.vo.AfterSaleTicketVO;
import com.chaos.examples.crm.ticket.service.AfterSaleTicketService;
import com.chaos.security.annotation.RequireAccess;
import com.chaos.web.idempotent.Idempotent;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 售后工单 REST 控制器（LAYERED 架构 Controller 层）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@RestController
@RequestMapping("/api/crm/tickets")
public class AfterSaleTicketController {

    private final AfterSaleTicketService afterSaleTicketService;

    public AfterSaleTicketController(AfterSaleTicketService afterSaleTicketService) {
        this.afterSaleTicketService = afterSaleTicketService;
    }

    /**
     * 提交售后工单。
     */
    @PostMapping("/create")
    @Idempotent
    @RequireAccess(action = "crm:ticket:create", resourceType = "ticket", resourceId = "#dto.ticketNo")
    public AfterSaleTicketVO create(@Valid @RequestBody CreateTicketDTO dto) {
        return afterSaleTicketService.createTicket(dto);
    }
}
