package com.chaos.examples.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.exception.BizException;
import com.chaos.core.result.PageResult;
import com.chaos.domain.event.IntegrationEvent;
import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.examples.order.application.command.CreateOrderCommand;
import com.chaos.examples.order.application.port.OrderQueryRepository;
import com.chaos.examples.order.application.query.OrderPageQuery;
import com.chaos.examples.order.application.result.OrderResult;
import com.chaos.examples.order.domain.model.Order;
import com.chaos.examples.order.domain.repository.OrderRepository;
import com.chaos.examples.order.infrastructure.messaging.OrderCreatedIntegrationEventConverter;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.service.event.OutboxIntegrationEventRelay;
import com.chaos.service.transaction.TransactionExecutor;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 订单应用服务测试。
 */
class OrderApplicationServiceTest {

    private final List<OutboxEntry> outbox = new ArrayList<>();

    private final List<Order> saved = new ArrayList<>();

    private final AtomicReference<LoginUser> currentUser = new AtomicReference<>();

    private final OrderApplicationService service = new OrderApplicationService(
            new OrderRepository() {
                @Override
                public Order save(Order order) {
                    order.markPersisted(100L, LocalDateTime.now());
                    saved.add(order);
                    return order;
                }

                @Override
                public Optional<Order> findById(Long id) {
                    return saved.stream().filter(order -> id.equals(order.id())).findFirst();
                }
            },
            new OrderQueryRepository() {
                @Override
                public PageResult<OrderResult> pageOrders(OrderPageQuery query) {
                    return new PageResult<>(List.of(), 0, query.current(), query.size());
                }

                @Override
                public Optional<OrderResult> findByOrderNo(String orderNo) {
                    return Optional.empty();
                }
            },
            new OutboxIntegrationEventRelay(
                    event -> { },
                    (destination, event) -> outbox.add(new OutboxEntry(destination, event)),
                    List.of(new OrderCreatedIntegrationEventConverter())),
            new DirectTransactionExecutor(),
            () -> Optional.ofNullable(currentUser.get()));

    @AfterEach
    void clearLoginUser() {
        currentUser.set(null);
    }

    /**
     * 创建订单时租户取自登录用户，并在事务内写入 outbox。
     */
    @Test
    void shouldUseAuthenticatedTenantAndWriteOutbox() {
        currentUser.set(new LoginUser("10001", "alice", "tenant-a", Set.of("user"), Set.of("order:create")));

        OrderResult summary = service.createOrder(
                new CreateOrderCommand("A-100", "10001", new BigDecimal("9.90")));

        assertThat(summary.id()).isEqualTo(100L);
        assertThat(summary.tenantId()).isEqualTo("tenant-a");
        assertThat(outbox).singleElement().satisfies(entry -> {
            assertThat(entry.destination()).isEqualTo(OrderCreatedIntegrationEvent.TOPIC);
            assertThat(entry.event()).isInstanceOfSatisfying(OrderCreatedIntegrationEvent.class, event -> {
                assertThat(event.eventId()).isNotBlank();
                assertThat(event.aggregateId()).isEqualTo("A-100");
                assertThat(event.tenantId()).isEqualTo("tenant-a");
            });
        });
        assertThat(saved.getFirst().domainEvents()).isEmpty();
    }

    /**
     * 未登录时拒绝创建订单。
     */
    @Test
    void shouldRejectUnauthenticatedCreation() {
        assertThatThrownBy(() -> service.createOrder(
                new CreateOrderCommand("A-101", "10001", BigDecimal.ONE)))
                .isInstanceOf(BizException.class);
        assertThat(outbox).isEmpty();
    }

    /**
     * 普通买家不可伪造其他买家的 buyerId 创建订单，管理员可代客下单。
     */
    @Test
    void shouldRejectCrossBuyerCreationForNonAdmin() {
        currentUser.set(new LoginUser("10001", "alice", "tenant-a", Set.of("user"), Set.of("order:create")));
        assertThatThrownBy(() -> service.createOrder(
                new CreateOrderCommand("A-102", "10002", BigDecimal.TEN)))
                .isInstanceOf(BizException.class);

        currentUser.set(new LoginUser("10000", "admin", "tenant-a", Set.of("admin"), Set.of("order:create")));
        OrderResult adminCreated = service.createOrder(
                new CreateOrderCommand("A-103", "10002", BigDecimal.TEN));
        assertThat(adminCreated.buyerId()).isEqualTo("10002");
    }

    private record OutboxEntry(String destination, IntegrationEvent event) {
    }

    private static final class DirectTransactionExecutor implements TransactionExecutor {

        @Override
        public <T> T execute(Supplier<T> action) {
            return action.get();
        }

        @Override
        public void execute(Runnable action) {
            action.run();
        }
    }
}
