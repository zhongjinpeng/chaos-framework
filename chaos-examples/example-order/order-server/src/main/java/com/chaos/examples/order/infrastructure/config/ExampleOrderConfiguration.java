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
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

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
     *
     * <p>租户目录来自配置 {@code example.tenants.active} / {@code example.tenants.frozen}（生产经环境变量
     * {@code EXAMPLE_TENANTS_ACTIVE} 等注入），未配置时使用本地演示租户。真实业务应对接租户中心。</p>
     *
     * @param environment 环境配置
     * @return 租户状态提供者
     */
    @Bean
    public TenantStatusProvider tenantStatusProvider(Environment environment) {
        Binder binder = Binder.get(environment);
        Set<String> active = Set.copyOf(binder.bind("example.tenants.active", Bindable.listOf(String.class))
                .orElse(List.of("tenant-a", "tenant-b")));
        Set<String> frozen = Set.copyOf(binder.bind("example.tenants.frozen", Bindable.listOf(String.class))
                .orElse(List.of("tenant-frozen")));
        return tenantId -> {
            if (active.contains(tenantId)) {
                return new TenantDescriptor(tenantId, TenantStatus.ACTIVE, TenantPlan.empty(),
                        TenantIsolationMode.SHARED_SCHEMA);
            }
            if (frozen.contains(tenantId)) {
                return new TenantDescriptor(tenantId, TenantStatus.FROZEN, TenantPlan.empty(),
                        TenantIsolationMode.SHARED_SCHEMA);
            }
            return TenantDescriptor.unknown(tenantId);
        };
    }

    /**
     * 注册示例消息发布器，让 outbox 派发链路在没有 Kafka/RocketMQ 时也能完整运行。
     *
     * <p>只打印日志、不真正投递，因此生产 profile 下不注册：否则 outbox 会把消息标记为已发送而实际丢弃，
     * 并让 chaos-mq 的 Kafka/RocketMQ 发布器（{@code @ConditionalOnMissingBean}）失效。生产环境没有真实发布器时
     * 不启动派发器，消息保留在 outbox 表中，引入 spring-kafka 或 rocketmq-spring 后自动派发。</p>
     *
     * @return 示例消息发布器
     */
    @Bean
    @Profile("!prod & !production & !prd")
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
