package com.chaos.examples.crm.points.listener;

import com.chaos.examples.crm.customer.model.event.CustomerRegisteredEvent;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.service.PointsService;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 客户注册事件监听器（LAYERED 架构 {@code listener} 职责包）。
 *
 * <p>解耦订阅同一服务内 {@code crm-customer} 模块发布的 {@link CustomerRegisteredEvent}。
 * 由于 {@code TransactionalDomainEventPublisher} 在主业务事务 {@code AFTER_COMMIT} 阶段触发监听，
 * 写库监听器必须显式声明 {@link Propagation#REQUIRES_NEW} 开启独立新事务，确保欢迎积分可靠提交且不影响客户注册主链路。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class CustomerRegistrationPointsListener {

    /**
     * 享受高额欢迎积分的客户等级。
     */
    private static final String LEVEL_VIP = "VIP";

    /**
     * VIP 客户的欢迎积分。
     */
    private static final int WELCOME_POINTS_VIP = 200;

    /**
     * 普通客户的欢迎积分。
     */
    private static final int WELCOME_POINTS_STANDARD = 100;

    /**
     * 积分流水原因码：新客欢迎。
     */
    private static final String REASON_NEW_CUSTOMER_WELCOME = "NEW_CUSTOMER_WELCOME";

    /**
     * 欢迎积分流水的业务单号前缀，后接客户编码，保证同一客户只发放一次可追溯。
     */
    private static final String WELCOME_REF_PREFIX = "REG-";

    private final PointsService pointsService;

    public CustomerRegistrationPointsListener(PointsService pointsService) {
        this.pointsService = pointsService;
    }

    /**
     * 客户注册提交后自动发放新客欢迎积分（VIP 客户 200 分，普通客户 100 分）。
     *
     * @param event 客户注册成功公开事件
     */
    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void onCustomerRegistered(CustomerRegisteredEvent event) {
        int welcomePoints = LEVEL_VIP.equalsIgnoreCase(event.level()) ? WELCOME_POINTS_VIP : WELCOME_POINTS_STANDARD;
        pointsService.grantPoints(new GrantPointsDTO(
                event.tenantId(),
                event.customerId(),
                welcomePoints,
                REASON_NEW_CUSTOMER_WELCOME,
                WELCOME_REF_PREFIX + event.customerCode()));
    }
}
