package com.chaos.service.cqrs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.domain.event.IntegrationEvent;
import com.chaos.domain.model.AggregateRoot;
import com.chaos.domain.model.DomainEvent;
import com.chaos.service.event.DomainEventPublisher;
import com.chaos.service.event.IntegrationEventConverter;
import com.chaos.service.event.IntegrationEventPublisher;
import com.chaos.service.event.OutboxIntegrationEventPublisher;
import com.chaos.service.event.OutboxIntegrationEventRelay;
import com.chaos.service.event.TransactionalDomainEventPublisher;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CQRS 命令/查询总线与领域集成事件 Outbox 中继器单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class CqrsAndEventRelayTest {

    @Test
    void shouldDispatchCommandAndAskQueryWithO1Lookup() {
        CommandBus commandBus = new SpringCommandBus(List.of(new PlaceOrderHandler()));
        QueryBus queryBus = new SpringQueryBus(List.of(new OrderSummaryHandler()));

        Long id = commandBus.dispatch(new PlaceOrderCommand("SKU-1", 2));
        String summary = queryBus.ask(new OrderSummaryQuery(id));

        assertThat(id).isEqualTo(200L);
        assertThat(summary).isEqualTo("ORDER#200");
    }

    @Test
    void shouldRelayDomainEventsToInProcessPublisherAndOutboxPort() {
        List<DomainEvent> inProcess = new ArrayList<>();
        List<IntegrationEvent> outbox = new ArrayList<>();
        DomainEventPublisher domainPublisher = inProcess::add;

        OutboxIntegrationEventRelay relay = new OutboxIntegrationEventRelay(
                domainPublisher,
                (destination, event) -> outbox.add(event),
                List.of(new OrderCreatedConverter()));

        OrderAggregate aggregate = new OrderAggregate(99L);
        aggregate.markCreated();
        relay.relay(aggregate);

        assertThat(aggregate.domainEvents()).isEmpty();
        assertThat(inProcess).hasSize(1);
        assertThat(outbox).hasSize(1);
        assertThat(outbox.get(0).eventType()).isEqualTo("order.created");
    }

    @Test
    void shouldFailFastWhenConvertersRegisteredWithoutOutboxPort() {
        assertThatThrownBy(() -> new OutboxIntegrationEventRelay(
                event -> { }, null, List.of(new OrderCreatedConverter())))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("IntegrationEventOutboxPort");
    }

    @Test
    void shouldAllowMissingOutboxPortWhenNoConverterRegistered() {
        List<DomainEvent> inProcess = new ArrayList<>();
        OutboxIntegrationEventRelay relay = new OutboxIntegrationEventRelay(inProcess::add, null, List.of());

        OrderAggregate aggregate = new OrderAggregate(7L);
        aggregate.markCreated();
        relay.relay(aggregate);

        assertThat(inProcess).hasSize(1);
    }

    @Test
    void shouldSupportOneToManyConverterFanOutAndDirectDomainOrIntegrationPublishing() {
        List<DomainEvent> inProcess = new ArrayList<>();
        List<String> enqueuedDestinations = new ArrayList<>();
        OutboxIntegrationEventRelay[] relayRef = new OutboxIntegrationEventRelay[1];
        TransactionalDomainEventPublisher domainPublisher = new TransactionalDomainEventPublisher(
                event -> inProcess.add((DomainEvent) event), () -> relayRef[0]);
        OutboxIntegrationEventRelay relay = new OutboxIntegrationEventRelay(
                domainPublisher,
                (destination, event) -> enqueuedDestinations.add(destination + ":" + event.eventType()),
                List.of(new OrderCreatedConverter(), new OrderCreatedAnalyticsConverter()));
        relayRef[0] = relay;

        OrderAggregate aggregate = new OrderAggregate(101L);
        aggregate.markCreated();
        relay.relay(aggregate);
        assertThat(inProcess).hasSize(1);
        assertThat(enqueuedDestinations).containsExactly(
                "chaos.order.events:order.created",
                "chaos.analytics.events:order.created");

        enqueuedDestinations.clear();
        domainPublisher.publish(new OrderCreatedDomainEvent("e-2", "102", Instant.now()));
        assertThat(enqueuedDestinations).containsExactly(
                "chaos.order.events:order.created",
                "chaos.analytics.events:order.created");

        enqueuedDestinations.clear();
        IntegrationEventPublisher directPublisher = new OutboxIntegrationEventPublisher(
                (destination, event) -> enqueuedDestinations.add(destination + ":" + event.eventType()));
        directPublisher.publishAll("chaos.layered.events", List.of(
                new OrderCreatedIntegrationEvent("e-3", "103", Instant.now())));
        assertThat(enqueuedDestinations).containsExactly("chaos.layered.events:order.created");

        IntegrationEventPublisher unconfiguredPublisher = new OutboxIntegrationEventPublisher(null);
        assertThatThrownBy(() -> unconfiguredPublisher.publish(
                "chaos.layered.events", new OrderCreatedIntegrationEvent("e-4", "104", Instant.now())))
                .isInstanceOf(ChaosDiagnosticException.class);
    }

    private record PlaceOrderCommand(String sku, int qty) implements Command<Long> {
    }

    private static final class PlaceOrderHandler implements CommandHandler<PlaceOrderCommand, Long> {
        @Override
        public Class<PlaceOrderCommand> commandType() {
            return PlaceOrderCommand.class;
        }

        @Override
        public Long handle(PlaceOrderCommand command) {
            return command.qty() * 100L;
        }
    }

    private record OrderSummaryQuery(Long orderId) implements Query<String> {
    }

    private static final class OrderSummaryHandler implements QueryHandler<OrderSummaryQuery, String> {
        @Override
        public Class<OrderSummaryQuery> queryType() {
            return OrderSummaryQuery.class;
        }

        @Override
        public String handle(OrderSummaryQuery query) {
            return "ORDER#" + query.orderId();
        }
    }

    private static final class OrderAggregate extends AggregateRoot<Long> {
        private final Long id;

        private OrderAggregate(Long id) {
            this.id = id;
        }

        @Override
        public Long id() {
            return id;
        }

        void markCreated() {
            registerEvent(new OrderCreatedDomainEvent("e-1", id.toString(), Instant.now()));
        }
    }

    private record OrderCreatedDomainEvent(String eventId, String aggregateId, Instant occurredAt)
            implements DomainEvent {
    }

    private record OrderCreatedIntegrationEvent(String eventId, String aggregateId, Instant occurredAt)
            implements IntegrationEvent {
        @Override
        public String eventType() {
            return "order.created";
        }
    }

    private static final class OrderCreatedConverter
            implements IntegrationEventConverter<OrderCreatedDomainEvent, OrderCreatedIntegrationEvent> {
        @Override
        public Class<OrderCreatedDomainEvent> domainEventType() {
            return OrderCreatedDomainEvent.class;
        }

        @Override
        public String destination() {
            return "chaos.order.events";
        }

        @Override
        public OrderCreatedIntegrationEvent convert(OrderCreatedDomainEvent domainEvent) {
            return new OrderCreatedIntegrationEvent(
                    domainEvent.eventId(), domainEvent.aggregateId(), domainEvent.occurredAt());
        }
    }

    private static final class OrderCreatedAnalyticsConverter
            implements IntegrationEventConverter<OrderCreatedDomainEvent, OrderCreatedIntegrationEvent> {
        @Override
        public Class<OrderCreatedDomainEvent> domainEventType() {
            return OrderCreatedDomainEvent.class;
        }

        @Override
        public String destination() {
            return "chaos.analytics.events";
        }

        @Override
        public OrderCreatedIntegrationEvent convert(OrderCreatedDomainEvent domainEvent) {
            return new OrderCreatedIntegrationEvent(
                    domainEvent.eventId(), domainEvent.aggregateId(), domainEvent.occurredAt());
        }
    }
}
