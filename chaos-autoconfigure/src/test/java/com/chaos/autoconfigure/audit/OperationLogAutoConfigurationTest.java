package com.chaos.autoconfigure.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.jdbc.JdbcAuditEventRepository;
import com.chaos.audit.operation.OperationLog;
import com.chaos.autoconfigure.audit.jdbc.ChaosAuditJdbcAutoConfiguration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcOperations;

/**
 * 操作日志与审计查询自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class OperationLogAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, JacksonAutoConfiguration.class,
                    ChaosAuditAutoConfiguration.class, ChaosAuditJdbcAutoConfiguration.class))
            .withUserConfiguration(OperationConfiguration.class);

    @Test
    void annotatedBeanShouldPublishOperationLog() {
        contextRunner.run(context -> {
            OrderOperations orderOperations = context.getBean(OrderOperations.class);
            assertThat(AopUtils.isAopProxy(orderOperations)).isTrue();

            orderOperations.cancel("A-1");

            List<AuditEvent> events = context.getBean(OperationConfiguration.class).events;
            assertThat(events).singleElement().satisfies(event -> {
                assertThat(event.action()).isEqualTo("operation.order.cancel");
                assertThat(event.attributes()).containsEntry("description", "取消订单 A-1");
            });
        });
    }

    @Test
    void operationLogCanBeDisabled() {
        contextRunner.withPropertyValues("chaos.audit.operation-log-enabled=false")
                .run(context -> assertThat(AopUtils.isAopProxy(context.getBean(OrderOperations.class))).isFalse());
    }

    @Test
    void auditRepositoryAndRetentionShouldFollowJdbcSettings() {
        contextRunner.withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withPropertyValues("chaos.audit.jdbc.enabled=true", "chaos.audit.jdbc.retention=180d")
                .run(context -> {
                    assertThat(context).hasSingleBean(JdbcAuditEventRepository.class);
                    assertThat(context).hasBean("chaosAuditRetentionTask");
                });
        contextRunner.withBean(JdbcOperations.class, () -> mock(JdbcOperations.class))
                .withPropertyValues("chaos.audit.jdbc.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean("chaosAuditRetentionTask"));
    }

    @Configuration(proxyBeanMethods = false)
    static class OperationConfiguration {

        final List<AuditEvent> events = new ArrayList<>();

        @Bean
        AuditEventPublisher capturingAuditEventPublisher() {
            return events::add;
        }

        @Bean
        OrderOperations orderOperations() {
            return new OrderOperations();
        }
    }

    static class OrderOperations {

        @OperationLog(module = "order", action = "cancel", description = "取消订单 #{#orderNo}")
        public void cancel(String orderNo) {
        }
    }
}
