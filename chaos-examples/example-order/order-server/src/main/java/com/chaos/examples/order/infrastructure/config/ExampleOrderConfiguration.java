package com.chaos.examples.order.infrastructure.config;

import com.chaos.examples.order.infrastructure.messaging.LoggingMessagePublisher;
import com.chaos.mq.MessagePublisher;
import com.chaos.mybatis.datascope.DataScopeCondition;
import com.chaos.mybatis.datascope.DataScopeProvider;
import com.chaos.security.api.auth.LoginUserProvider;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 订单服务示例配置。
 *
 * @author Michael
 * @since 1.0.0
 */
@Configuration(proxyBeanMethods = false)
public class ExampleOrderConfiguration {

    /**
     * 注册示例租户状态提供者。
     */
    @Bean
    public TenantStatusProvider tenantStatusProvider() {
        return tenantId -> switch (tenantId) {
            case "tenant-a", "tenant-b" -> new TenantDescriptor(
                    tenantId,
                    TenantStatus.ACTIVE,
                    TenantPlan.empty(),
                    TenantIsolationMode.SHARED_SCHEMA
            );
            case "tenant-frozen" -> new TenantDescriptor(
                    tenantId,
                    TenantStatus.FROZEN,
                    TenantPlan.empty(),
                    TenantIsolationMode.SHARED_SCHEMA
            );
            default -> TenantDescriptor.unknown(tenantId);
        };
    }

    /**
     * 注册示例消息发布器，让 outbox 派发链路在没有 Kafka/RocketMQ 时也能完整运行。
     */
    @Bean
    public MessagePublisher exampleMessagePublisher() {
        return new LoggingMessagePublisher();
    }

    /**
     * 注册示例数据权限提供者。
     *
     * <p>admin 角色可查看当前租户全部订单，普通用户只能查看自己作为买家的订单。</p>
     */
    @Bean
    public DataScopeProvider dataScopeProvider(LoginUserProvider loginUserProvider) {
        return scope -> {
            if (!"order".equals(scope)) {
                return Optional.empty();
            }
            return loginUserProvider.currentUser()
                    .map(user -> user.roles().contains("admin")
                            ? DataScopeCondition.eq("tenant_id", user.tenantId())
                            : DataScopeCondition.eq("buyer_id", user.userId()));
        };
    }
}
