package com.chaos.examples.order.domain.model.order;

import com.chaos.examples.order.domain.event.OrderCreatedEvent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.domain.model.DomainException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/**
 * 订单聚合根测试。
 */
class OrderTest {

    /**
     * 创建订单应进入 CREATED 状态并注册订单创建事件。
     */
    @Test
    void shouldRegisterCreatedEventWhenCreatingOrder() {
        Order order = Order.create("A-001", "tenant-a", "10001", new BigDecimal("12.50"));

        assertThat(order.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(order.domainEvents()).singleElement()
                .isInstanceOfSatisfying(OrderCreatedEvent.class, event -> {
                    assertThat(event.aggregateId()).isEqualTo("A-001");
                    assertThat(event.tenantId()).isEqualTo("tenant-a");
                    assertThat(event.eventId()).isNotBlank();
                });
    }

    /**
     * 金额必须大于 0。
     */
    @Test
    void shouldRejectNonPositiveAmount() {
        assertThatThrownBy(() -> Order.create("A-002", "tenant-a", "10001", BigDecimal.ZERO))
                .isInstanceOf(DomainException.class);
    }

    /**
     * 从持久化数据还原时不产生事件。
     */
    @Test
    void shouldNotRegisterEventWhenRestoring() {
        Order order = Order.restore(1L, "A-003", "tenant-a", "10001", BigDecimal.TEN, OrderStatus.PAID, LocalDateTime.now());

        assertThat(order.domainEvents()).isEmpty();
        assertThat(order.id()).isEqualTo(1L);
    }

    /**
     * 富领域行为应内聚约束订单状态流转规则。
     */
    @Test
    void shouldEnforcePayAndCancelStateTransitions() {
        Order order = Order.create("A-004", "tenant-a", "10001", new BigDecimal("50.00"));
        order.pay();
        assertThat(order.status()).isEqualTo(OrderStatus.PAID);

        assertThatThrownBy(order::pay).isInstanceOf(DomainException.class);
        assertThatThrownBy(order::cancel).isInstanceOf(DomainException.class);

        Order cancelable = Order.create("A-005", "tenant-a", "10001", new BigDecimal("20.00"));
        cancelable.cancel();
        assertThat(cancelable.status()).isEqualTo(OrderStatus.CANCELED);
        cancelable.cancel();
        assertThat(cancelable.status()).isEqualTo(OrderStatus.CANCELED);
    }

    /**
     * 必填字段为空或空白、金额为空时拒绝创建。
     */
    @Test
    void shouldRejectMissingRequiredFields() {
        assertThatThrownBy(() -> Order.create("A-006", "tenant-a", "10001", null))
                .isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> Order.create(null, "tenant-a", "10001", BigDecimal.ONE))
                .isInstanceOf(DomainException.class).hasMessageContaining("orderNo");
        assertThatThrownBy(() -> Order.create("A-006", " ", "10001", BigDecimal.ONE))
                .isInstanceOf(DomainException.class).hasMessageContaining("tenantId");
    }

    /**
     * 持久化后回填主键与版本；版本为空时保留原版本。
     */
    @Test
    void shouldKeepVersionWhenPersistedWithoutNewVersion() {
        Order order = Order.restore(1L, "A-007", "tenant-a", "10001", BigDecimal.TEN, OrderStatus.CREATED,
                null, 3L);
        assertThat(order.version()).isEqualTo(3L);

        LocalDateTime createdAt = LocalDateTime.of(2026, 12, 5, 8, 0);
        order.markPersisted(2L, createdAt, null);

        assertThat(order.id()).isEqualTo(2L);
        assertThat(order.version()).isEqualTo(3L);
        order.markPersisted(2L, createdAt, 4L);
        assertThat(order.version()).isEqualTo(4L);
    }

    /**
     * 状态编码与 1.0.0 起库内存储的枚举名保持一致，未知编码拒绝还原。
     */
    @Test
    void shouldMapStatusCodesBackwardCompatibly() {
        for (OrderStatus status : OrderStatus.values()) {
            assertThat(status.code()).isEqualTo(status.name());
            assertThat(OrderStatus.fromCode(status.code())).isSameAs(status);
        }
        assertThatThrownBy(() -> OrderStatus.fromCode("SHIPPED"))
                .isInstanceOf(DomainException.class).hasMessageContaining("SHIPPED");
        assertThatThrownBy(() -> OrderStatus.fromCode(null)).isInstanceOf(DomainException.class);
    }
}
