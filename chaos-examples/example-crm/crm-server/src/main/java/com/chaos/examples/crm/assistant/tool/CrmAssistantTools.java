package com.chaos.examples.crm.assistant.tool;

import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.AiToolParam;
import com.chaos.core.context.RequestContext;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.examples.crm.assistant.model.vo.CustomerBriefVO;
import com.chaos.examples.crm.assistant.model.vo.TicketCreatedVO;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.crm.ticket.model.dto.CreateTicketDTO;
import com.chaos.examples.crm.ticket.model.vo.AfterSaleTicketVO;
import com.chaos.examples.crm.ticket.service.AfterSaleTicketService;
import com.chaos.security.annotation.RequireAccess;
import org.springframework.stereotype.Component;

/**
 * 坐席助手可用的工具。每个方法都复用 REST 接口同样的权限动作（{@code @RequireAccess}）与业务服务：
 * 模型只是换了一种方式发起调用，不能借此绕过权限。权限不足时 {@code PermissionDeniedException} 的消息会返回给模型，
 * 由模型告诉坐席。
 *
 * @author Michael
 * @since 4.1.0
 */
@Component
public class CrmAssistantTools {

    static final String TICKET_NUMBER_RULE = "after-sale-ticket";

    private final CustomerService customerService;
    private final PointsService pointsService;
    private final AfterSaleTicketService afterSaleTicketService;
    private final BusinessNumberGenerator businessNumberGenerator;

    public CrmAssistantTools(CustomerService customerService, PointsService pointsService,
                             AfterSaleTicketService afterSaleTicketService,
                             BusinessNumberGenerator businessNumberGenerator) {
        this.customerService = customerService;
        this.pointsService = pointsService;
        this.afterSaleTicketService = afterSaleTicketService;
        this.businessNumberGenerator = businessNumberGenerator;
    }

    @AiTool(name = "customerProfile", description = "按客户主键查询客户概要：编码、名称、等级、状态（ACTIVE 正常，FROZEN 冻结）")
    @RequireAccess(action = "crm:customer:read", resourceType = "customer", resourceId = "#customerId")
    public CustomerBriefVO customerProfile(@AiToolParam(description = "客户主键，正整数") Long customerId) {
        return CustomerBriefVO.from(customerService.getCustomerById(customerId));
    }

    @AiTool(name = "pointsBalance", description = "查询客户当前积分余额")
    @RequireAccess(action = "crm:points:read", resourceType = "points", resourceId = "#customerId")
    public PointsBalanceVO pointsBalance(@AiToolParam(description = "客户主键，正整数") Long customerId) {
        return new PointsBalanceVO(customerId, pointsService.getTotalPoints(customerId), 0, "");
    }

    @AiTool(name = "createAfterSaleTicket", confirm = true,
            description = "为客户的订单创建售后工单。只在坐席明确要求建单时调用；冻结客户不能建单。")
    @RequireAccess(action = "crm:ticket:create", resourceType = "ticket")
    public TicketCreatedVO createAfterSaleTicket(
            @AiToolParam(description = "客户主键，正整数") Long customerId,
            @AiToolParam(description = "关联订单号") String orderNo,
            @AiToolParam(description = "问题描述，一两句话概括客户反馈") String issueSummary) {
        String ticketNo = businessNumberGenerator.next(TICKET_NUMBER_RULE, RequestContext.tenantId());
        AfterSaleTicketVO ticket = afterSaleTicketService.createTicket(
                new CreateTicketDTO(ticketNo, customerId, orderNo, issueSummary, 0));
        return new TicketCreatedVO(ticket.ticketNo(), ticket.status());
    }
}
