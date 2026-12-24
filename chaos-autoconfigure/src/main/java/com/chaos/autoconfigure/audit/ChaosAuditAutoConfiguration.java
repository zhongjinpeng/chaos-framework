package com.chaos.autoconfigure.audit;

import com.chaos.audit.AuditAttributeSanitizer;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.DefaultAuditAttributeSanitizer;
import com.chaos.audit.LoggingAuditEventPublisher;
import com.chaos.audit.NoopAuditEventPublisher;
import com.chaos.audit.operation.OperationLogAdvisor;
import com.chaos.audit.operation.OperationLogInterceptor;
import com.chaos.core.change.DataChange;
import com.chaos.core.metrics.ChaosMetrics;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;

/**
 * 审计自动装配。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration
@ConditionalOnClass(AuditEventPublisher.class)
@EnableConfigurationProperties(ChaosAuditProperties.class)
public class ChaosAuditAutoConfiguration {

    /**
     * 注册默认审计属性脱敏器，所有发布器共享同一套脱敏策略。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuditAttributeSanitizer auditAttributeSanitizer(ChaosAuditProperties properties) {
        return AuditPublishers.sanitizer(
                DefaultAuditAttributeSanitizer.DEFAULT_SENSITIVE_KEYWORDS,
                DefaultAuditAttributeSanitizer.DEFAULT_MASK_VALUE,
                properties.getSanitizer());
    }

    /**
     * 注册默认日志审计发布器，输出前对扩展属性脱敏。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.audit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AuditEventPublisher auditEventPublisher(
            AuditAttributeSanitizer auditAttributeSanitizer,
            ChaosAuditProperties properties,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return AuditPublishers.wrap(
                new LoggingAuditEventPublisher(auditAttributeSanitizer), properties, metricsProvider.getIfAvailable());
    }

    /**
     * 审计关闭时注册空发布器，避免下游组件做空判断。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.audit", name = "enabled", havingValue = "false")
    public AuditEventPublisher noopAuditEventPublisher() {
        return new NoopAuditEventPublisher();
    }

    /**
     * 操作日志：拦截 {@code @OperationLog} 方法并发布审计事件。需要 Spring AOP 与 SpEL（Spring 应用默认具备）。
     */
    /**
     * 把运维端点（outbox 死信、流程与 Saga、文件任务、Kafka / RocketMQ 死信）的写操作发布为审计事件。
     *
     * <p>发布器在首次记录时才获取，JDBC 等其他自动配置提供的发布器同样生效；没有引入 chaos-audit 时
     * 这个 Bean 不存在，端点只保留 WARN 日志。</p>
     */
    @Bean
    @ConditionalOnMissingBean(com.chaos.core.ops.OpsAuditRecorder.class)
    public com.chaos.core.ops.OpsAuditRecorder chaosOpsAuditRecorder(
            ObjectProvider<AuditEventPublisher> auditEventPublisher) {
        return com.chaos.audit.ops.AuditEventOpsAuditRecorder.lazy(auditEventPublisher::getIfAvailable);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {"org.springframework.aop.support.AbstractPointcutAdvisor",
            "org.springframework.expression.spel.standard.SpelExpressionParser",
            "com.chaos.audit.operation.OperationLogAdvisor", "tools.jackson.databind.ObjectMapper"})
    static class OperationLogConfiguration {

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean
        static OperationLogAdvisor operationLogAdvisor(ObjectProvider<AuditEventPublisher> auditEventPublisher,
                ObjectProvider<ObjectMapper> objectMapper) {
            // Advisor 是基础设施 Bean，提前创建；发布器与 ObjectMapper 延迟到第一次记录时再取，避免过早初始化业务 Bean。
            AuditEventPublisher lazyPublisher = event -> auditEventPublisher.getObject().publish(event);
            return new OperationLogAdvisor(new OperationLogInterceptor(lazyPublisher,
                    changes -> toJson(objectMapper, changes)));
        }

        /**
         * 确保容器中注册 AOP 自动代理创建器，使单独引入 {@code chaos-audit-starter}（未引入 {@code chaos-security}
         * 或 {@code spring-boot-starter-aop}）时 {@code @OperationLog} 同样生效。
         */
        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean(name = "chaosAuditAutoProxyRegistrar")
        static org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor chaosAuditAutoProxyRegistrar() {
            return new org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor() {
                @Override
                public void postProcessBeanDefinitionRegistry(
                        org.springframework.beans.factory.support.BeanDefinitionRegistry registry) {
                    org.springframework.aop.config.AopConfigUtils.registerAutoProxyCreatorIfNecessary(registry);
                }
            };
        }

        private static String toJson(ObjectProvider<ObjectMapper> objectMapper, List<DataChange> changes) {
            ObjectMapper mapper = objectMapper.getIfAvailable();
            if (mapper == null) {
                return changes.toString();
            }
            try {
                return mapper.writeValueAsString(changes);
            } catch (JacksonException ex) {
                return changes.toString();
            }
        }
    }
}
