package com.chaos.examples.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.examples.order.domain.model.order.Order;
import com.chaos.service.event.OutboxIntegrationEventRelay;
import com.chaos.service.transaction.TransactionExecutor;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 订单服务集成事件 Outbox 装配测试。
 *
 * <p>启动完整应用上下文，验证“领域事件 → 转换器 → {@code IntegrationEventOutboxPort} → outbox 表”整条链路
 * 由自动配置接通：中继器在注册了转换器却缺少 Outbox 端口时会启动失败，本测试保证示例服务的装配正确。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@SpringBootTest(properties = {
        "chaos.mq.outbox.dispatcher.enabled=false",
        "management.health.redis.enabled=false",
        // 单元测试环境无 Redis：排除 Redisson（其客户端创建时即建连），雪花节点改用静态配置，框架回退到内存实现
        "spring.autoconfigure.exclude=org.redisson.spring.starter.RedissonAutoConfigurationV4",
        "chaos.mybatis.id-generator.node-allocation=static",
        "chaos.mybatis.id-generator.worker-id=1",
        "chaos.mybatis.id-generator.datacenter-id=1"
})
class OrderOutboxWiringTest {

    @Autowired
    private OutboxIntegrationEventRelay outboxIntegrationEventRelay;

    @Autowired
    private TransactionExecutor transactionExecutor;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void createdOrderEventShouldBeWrittenToOutboxInsideBusinessTransaction() {
        Order order = Order.create("ORD-OUTBOX-1", "tenant-a", "buyer-1", new BigDecimal("12.50"));

        transactionExecutor.execute(() -> {
            outboxIntegrationEventRelay.relay(order);
            return null;
        });

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chaos_mq_outbox WHERE topic = ?",
                Integer.class,
                OrderCreatedIntegrationEvent.TOPIC);
        assertThat(rows).isEqualTo(1);
        assertThat(order.domainEvents()).isEmpty();
    }
}
