package com.chaos.examples.crm.points.listener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.exception.BizException;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.examples.crm.api.error.CrmErrorCode;
import com.chaos.examples.crm.customer.service.CustomerService;
import com.chaos.examples.crm.points.model.dto.GrantPointsDTO;
import com.chaos.examples.crm.points.service.PointsService;
import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 订单已创建集成事件消费：本地 DTO 转换、积分规则与按事件 ID 幂等。
 *
 * @author Michael
 * @since 1.0.0
 */
class OrderCreatedPointsListenerTest {

    private final PointsService pointsService = mock(PointsService.class);

    private final CustomerService customerService = mock(CustomerService.class);

    private final OrderCreatedPointsListener handler = new OrderCreatedPointsListener(pointsService, customerService);

    private final OrderCreatedKafkaListener kafkaListener = new OrderCreatedKafkaListener(
            new ReliableMessageConsumerFactory(
                    new InMemoryIdempotentRepository(),
                    true,
                    "example-crm-service",
                    "example-crm-service",
                    Duration.ofDays(1),
                    Duration.ofMinutes(5),
                    com.chaos.mq.consumer.ContextHeaderTrustPolicy.of(true, java.util.List.of("example.order.*"))),
            handler);

    @Test
    void sameEventDeliveredTwiceShouldAwardPointsOnce() {
        OrderCreatedIntegrationEvent event = event("evt-1", "1001", "188.90");

        kafkaListener.onMessage(record(event));
        kafkaListener.onMessage(record(event));

        ArgumentCaptor<GrantPointsDTO> grant = ArgumentCaptor.forClass(GrantPointsDTO.class);
        verify(pointsService, times(1)).grantPoints(grant.capture());
        assertThat(grant.getValue().customerId()).isEqualTo(1001L);
        assertThat(grant.getValue().points()).isEqualTo(188);
        assertThat(grant.getValue().reason()).isEqualTo(OrderCreatedPointsListener.REASON_ORDER_REWARD);
        assertThat(grant.getValue().refBizNo()).isEqualTo("ORD-evt-1");
    }

    @Test
    void differentEventsShouldEachAwardPoints() {
        kafkaListener.onMessage(record(event("evt-2", "1001", "10.00")));
        kafkaListener.onMessage(record(event("evt-3", "1001", "20.00")));

        verify(pointsService, times(2)).grantPoints(any());
    }

    @Test
    void shouldCapRewardPointsAtSingleGrantLimit() {
        kafkaListener.onMessage(record(event("evt-4", "1001", "250000.00")));

        ArgumentCaptor<GrantPointsDTO> grant = ArgumentCaptor.forClass(GrantPointsDTO.class);
        verify(pointsService).grantPoints(grant.capture());
        assertThat(grant.getValue().points()).isEqualTo(10_000);
    }

    @Test
    void shouldIgnoreBuyersThatAreNotCrmCustomers() {
        when(customerService.getCustomerById(404L)).thenThrow(new BizException(CrmErrorCode.CUSTOMER_NOT_FOUND));

        kafkaListener.onMessage(record(event("evt-5", "buyer-alice", "99.00")));
        kafkaListener.onMessage(record(event("evt-6", "404", "99.00")));
        kafkaListener.onMessage(record(event("evt-7", "1001", "0.50")));

        verify(pointsService, never()).grantPoints(any());
    }

    @Test
    void shouldSkipEventWhoseTenantDiffersFromMessageTenant() {
        OrderCreatedIntegrationEvent event = event("evt-9", "1001", "99.00");
        ConsumerRecord<String, OrderCreatedIntegrationEvent> record =
                new ConsumerRecord<>(OrderCreatedIntegrationEvent.TOPIC, 0, 0L, event.aggregateId(), event);
        record.headers().add(MessageHeaders.MESSAGE_ID, event.eventId().getBytes(StandardCharsets.UTF_8));
        record.headers().add("X-Tenant-Id", "tenant-b".getBytes(StandardCharsets.UTF_8));

        kafkaListener.onMessage(record);

        verify(pointsService, never()).grantPoints(any());
    }

    @Test
    void shouldConvertIntegrationEventToLocalDto() {
        var reward = OrderCreatedPointsListener.toReward(event("evt-8", "1001", "66.60"));

        assertThat(reward.eventId()).isEqualTo("evt-8");
        assertThat(reward.tenantId()).isEqualTo("tenant-a");
        assertThat(reward.customerId()).isEqualTo(1001L);
        assertThat(reward.orderNo()).isEqualTo("ORD-evt-8");
        assertThat(reward.orderAmount()).isEqualByComparingTo("66.60");
        assertThat(OrderCreatedPointsListener.toReward(null)).isNull();
    }

    private static OrderCreatedIntegrationEvent event(String eventId, String buyerId, String amount) {
        return new OrderCreatedIntegrationEvent(
                eventId, "ORD-" + eventId, "tenant-a", buyerId, new BigDecimal(amount), Instant.parse("2026-12-09T08:00:00Z"));
    }

    private static ConsumerRecord<String, OrderCreatedIntegrationEvent> record(OrderCreatedIntegrationEvent event) {
        ConsumerRecord<String, OrderCreatedIntegrationEvent> record =
                new ConsumerRecord<>(OrderCreatedIntegrationEvent.TOPIC, 0, 0L, event.aggregateId(), event);
        record.headers().add(MessageHeaders.MESSAGE_ID, event.eventId().getBytes(StandardCharsets.UTF_8));
        record.headers().add("X-Tenant-Id", event.tenantId().getBytes(StandardCharsets.UTF_8));
        return record;
    }
}
