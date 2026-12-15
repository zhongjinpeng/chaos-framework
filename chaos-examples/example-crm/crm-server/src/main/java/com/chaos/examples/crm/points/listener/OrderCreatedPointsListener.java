package com.chaos.examples.crm.points.listener;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.model.dto.OrderRewardPointsDTO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.consumer.MessageConsumer;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 订单已创建集成事件的业务消费者（LAYERED 架构 {@code listener} 职责包）：按订单金额为下单客户发放消费积分。
 *
 * <p>示范跨服务异步协作：订单服务通过 Outbox 可靠投递 {@link OrderCreatedIntegrationEvent}，
 * CRM 消费后先转换为本地 {@link OrderRewardPointsDTO}，再调用积分服务。本类只包含业务处理逻辑，不绑定具体 MQ：
 * Kafka 监听入口见 {@link OrderCreatedKafkaListener}，它通过 {@code ReliableMessageConsumerFactory}
 * 为本类叠加上游上下文还原与按事件 ID（消息 ID）的消费幂等，重复投递不会重复发放积分。</p>
 *
 * <p>积分写入消息头还原出的租户（与事件载荷中的租户不一致时丢弃该消息）。</p>
 *
 * <p>示例约定：订单的 {@code buyerId} 即 CRM 客户主键。买家不是 CRM 客户（非数字或客户不存在）时记录日志并忽略，
 * 不抛异常，避免消息无限重试；其他异常原样抛出，由 MQ 重投。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
public class OrderCreatedPointsListener implements MessageConsumer<OrderCreatedIntegrationEvent> {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderCreatedPointsListener.class);

    /**
     * 积分流水原因码：下单奖励。
     */
    static final String REASON_ORDER_REWARD = "ORDER_REWARD";

    /**
     * 单笔订单奖励积分上限，与积分服务的单笔发放上限一致。
     */
    private static final int MAX_REWARD_POINTS = 10_000;

    private final PointsService pointsService;

    private final CustomerService customerService;

    public OrderCreatedPointsListener(PointsService pointsService, CustomerService customerService) {
        this.pointsService = pointsService;
        this.customerService = customerService;
    }

    /**
     * 消费订单已创建事件：转换为本地 DTO 后按每 1 元 1 积分（向下取整，单笔上限 10000）发放积分。
     *
     * @param message 订单已创建集成事件消息
     */
    @Override
    public void consume(MessageEnvelope<OrderCreatedIntegrationEvent> message) {
        OrderRewardPointsDTO reward = toReward(message.payload());
        if (reward == null) {
            return;
        }
        // 积分写入消息头还原出的当前租户；载荷中的租户与之不一致说明消息被篡改或上游传播有误，记录后丢弃，不做重试。
        String currentTenant = RequestContext.tenantId();
        if (currentTenant.isBlank() || !currentTenant.equals(reward.tenantId())) {
            LOGGER.warn("Order {} event tenant does not match the message tenant context, skip order reward points",
                    reward.orderNo());
            return;
        }
        try {
            customerService.getCustomerById(reward.customerId());
        } catch (BizException ex) {
            LOGGER.warn("Order {} buyer {} is not a CRM customer, skip order reward points: {}",
                    reward.orderNo(), reward.customerId(), ex.getMessage());
            return;
        }
        int points = rewardPoints(reward.orderAmount());
        if (points <= 0) {
            return;
        }
        pointsService.grantPoints(new GrantPointsDTO(
                reward.customerId(), points, REASON_ORDER_REWARD, reward.orderNo()));
    }

    /**
     * 把订单服务的集成事件转换为 CRM 本地 DTO；买家 ID 不是 CRM 客户主键时返回 {@code null}。
     */
    static OrderRewardPointsDTO toReward(OrderCreatedIntegrationEvent event) {
        if (event == null) {
            return null;
        }
        Long customerId;
        try {
            customerId = Long.valueOf(event.buyerId());
        } catch (NumberFormatException ex) {
            LOGGER.warn("Order {} buyer id {} is not a CRM customer id, skip order reward points",
                    event.aggregateId(), event.buyerId());
            return null;
        }
        return new OrderRewardPointsDTO(event.eventId(), event.tenantId(), customerId, event.aggregateId(), event.amount());
    }

    private static int rewardPoints(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return 0;
        }
        return amount.setScale(0, RoundingMode.DOWN).min(BigDecimal.valueOf(MAX_REWARD_POINTS)).intValueExact();
    }
}
