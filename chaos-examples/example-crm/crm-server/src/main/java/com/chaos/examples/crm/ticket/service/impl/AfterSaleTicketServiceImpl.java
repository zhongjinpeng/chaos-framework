package com.chaos.examples.crm.ticket.service.impl;

import com.chaos.core.exception.BizException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.examples.crm.customer.model.vo.CustomerVO;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.vo.PointsBalanceVO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.crm.ticket.client.OrderRemoteClient;
import com.chaos.examples.crm.ticket.client.dto.RemoteOrderDTO;
import com.chaos.examples.crm.ticket.entity.AfterSaleTicketEntity;
import com.chaos.examples.crm.ticket.mapper.AfterSaleTicketMapper;
import com.chaos.examples.crm.ticket.model.dto.CreateTicketDTO;
import com.chaos.examples.crm.ticket.model.vo.AfterSaleTicketVO;
import com.chaos.examples.crm.ticket.service.AfterSaleTicketService;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.auth.LoginUserProvider;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 售后工单业务服务实现（传统四层 LAYERED 架构 ServiceImpl 层）。
 *
 * <p>完整示范 LAYERED 架构下「跨服务调用」与「同服务跨子模块调用」的生产级组合范式：</p>
 * <ol>
 *     <li><b>跨微服务调用置于本地事务之外</b>：通过 {@link OrderRemoteClient} 调用外部订单服务核验原订单状态与金额，
 *     绝不在持有本地 JDBC 连接的情况下发起远程 HTTP 网络请求，防止慢调用耗尽连接池；</li>
 *     <li><b>同服务跨模块调用共享同一个本地事务</b>：在 {@link TransactionTemplate} 事务边界内依次调用兄弟子模块的公开接口
 *     {@link CustomerService#getRequiredActiveCustomer(Long)}、落库工单表、并调用 {@link PointsService#grantPoints(GrantPointsDTO)}
 *     发放关怀积分；若积分发放失败，售后工单插入自动随同一事务原子回滚。</li>
 * </ol>
 *
 * @author Michael
 * @since 1.0.0
 */
@Service
public class AfterSaleTicketServiceImpl implements AfterSaleTicketService {

    /**
     * 新建工单的初始状态。
     */
    private static final String STATUS_OPEN = "OPEN";

    /**
     * 积分流水原因码：售后关怀补偿。
     */
    private static final String REASON_AFTER_SALE_CARE = "AFTER_SALE_CARE";

    private final AfterSaleTicketMapper afterSaleTicketMapper;

    private final CustomerService customerService;

    private final PointsService pointsService;

    private final OrderRemoteClient orderRemoteClient;

    private final LoginUserProvider loginUserProvider;

    private final TransactionTemplate transactionTemplate;

    public AfterSaleTicketServiceImpl(
            AfterSaleTicketMapper afterSaleTicketMapper,
            CustomerService customerService,
            PointsService pointsService,
            OrderRemoteClient orderRemoteClient,
            LoginUserProvider loginUserProvider,
            TransactionTemplate transactionTemplate) {
        this.afterSaleTicketMapper = afterSaleTicketMapper;
        this.customerService = customerService;
        this.pointsService = pointsService;
        this.orderRemoteClient = orderRemoteClient;
        this.loginUserProvider = loginUserProvider;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public AfterSaleTicketVO createTicket(CreateTicketDTO dto) {
        LoginUser operator = requireLoginUser();

        // 第一步（本地数据库事务外）：跨微服务调用外部 example-order 核验原订单，不占用本地数据库连接！
        RemoteOrderDTO verifiedOrder = orderRemoteClient.getVerifiedOrder(dto.orderNo());
        // 业务规则留在服务层：远程客户端只负责调用与防腐转换，不同实现（Feign / RestClient）共享同一判定
        if (verifiedOrder.canceled()) {
            throw new BizException(CommonErrorCode.CONFLICT, "已取消订单不支持创建售后工单: " + dto.orderNo());
        }

        // 第二步（本地数据库事务内）：同服务内多子模块（crm-customer + crm-ticket + crm-points）原子协同！
        AfterSaleTicketVO created = transactionTemplate.execute(status -> {
            CustomerVO activeCustomer = customerService.getRequiredActiveCustomer(dto.customerId());

            LocalDateTime now = LocalDateTime.now();
            AfterSaleTicketEntity entity = new AfterSaleTicketEntity();
            entity.setTenantId(operator.tenantId());
            entity.setTicketNo(dto.ticketNo().trim());
            entity.setCustomerId(activeCustomer.id());
            entity.setOrderNo(verifiedOrder.orderNo());
            entity.setOrderAmount(verifiedOrder.amount());
            entity.setCarePoints(dto.carePoints());
            entity.setIssueSummary(dto.issueSummary().trim());
            entity.setStatus(STATUS_OPEN);
            entity.setVersion(0L);
            entity.setCreatedBy(operator.userId());
            entity.setCreatedAt(now);
            entity.setUpdatedBy(operator.userId());
            entity.setUpdatedAt(now);
            entity.setDeleted(0);
            afterSaleTicketMapper.insert(entity);

            int currentTotalPoints;
            if (dto.carePoints() > 0) {
                PointsBalanceVO balance = pointsService.grantPoints(new GrantPointsDTO(
                        operator.tenantId(),
                        activeCustomer.id(),
                        dto.carePoints(),
                        REASON_AFTER_SALE_CARE,
                        entity.getTicketNo()));
                currentTotalPoints = balance.totalPoints();
            } else {
                currentTotalPoints = pointsService.getTotalPoints(activeCustomer.id());
            }

            return new AfterSaleTicketVO(
                    entity.getId(),
                    entity.getTicketNo(),
                    activeCustomer.id(),
                    activeCustomer.name(),
                    entity.getOrderNo(),
                    entity.getOrderAmount(),
                    entity.getCarePoints(),
                    currentTotalPoints,
                    entity.getStatus(),
                    entity.getCreatedAt());
        });

        if (created == null) {
            throw new BizException(CommonErrorCode.INTERNAL_ERROR, "售后工单事务未返回结果");
        }
        return created;
    }

    private LoginUser requireLoginUser() {
        LoginUser user = loginUserProvider.currentUser()
                .orElseThrow(() -> new BizException(CommonErrorCode.UNAUTHORIZED));
        if (user.tenantId() == null || user.tenantId().isBlank()) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "当前用户未绑定租户");
        }
        return user;
    }
}
