package com.chaos.autoconfigure.audit.jdbc;

import com.chaos.audit.AuditAttributeSanitizer;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.DefaultAuditAttributeSanitizer;
import com.chaos.audit.LoggingAuditEventPublisher;
import com.chaos.audit.actuate.AuditEventsEndpoint;
import com.chaos.audit.jdbc.AuditRetentionPurger;
import com.chaos.audit.jdbc.JdbcAuditEventPublisher;
import com.chaos.audit.jdbc.JdbcAuditEventRepository;
import com.chaos.autoconfigure.audit.AuditPublishers;
import com.chaos.autoconfigure.audit.ChaosAuditProperties;
import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.id.IdGenerator;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.schedule.PeriodicTask;
import tools.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ClassUtils;

/**
 * JDBC 审计持久化自动装配。
 *
 * <p>该自动装配先于默认日志审计自动装配执行。只有显式开启 {@code chaos.audit.jdbc.enabled=true}
 * 且存在 {@code JdbcOperations} 时，才注册 JDBC 发布器覆盖默认日志发布器。</p>
 *
 * <p>顺序声明拆成 {@code @AutoConfiguration(beforeName)} 与 {@code @AutoConfigureAfter} 两处，
 * 语义等价于在 {@code @AutoConfiguration} 中同时声明 before/after，保持与架构约束测试一致。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(beforeName = "com.chaos.autoconfigure.audit.ChaosAuditAutoConfiguration")
@AutoConfigureAfter(name = {
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
})
@ConditionalOnClass({AuditEventPublisher.class, JdbcAuditEventPublisher.class})
@ConditionalOnProperty(prefix = "chaos.audit", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties({ChaosAuditJdbcProperties.class, ChaosAuditProperties.class})
public class ChaosAuditJdbcAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosAuditJdbcAutoConfiguration.class);

    /**
     * 显式开启 {@code chaos.audit.jdbc.enabled=true} 时校验容器中必须存在 {@code JdbcOperations}，避免静默回退为日志审计。
     */
    @Bean
    @ConditionalOnProperty(prefix = "chaos.audit.jdbc", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(name = "chaosAuditJdbcInfrastructureVerifier")
    public SmartInitializingSingleton chaosAuditJdbcInfrastructureVerifier(
            ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            ClassLoader classLoader = beanFactory.getBeanClassLoader() != null
                    ? beanFactory.getBeanClassLoader()
                    : ChaosAuditJdbcAutoConfiguration.class.getClassLoader();
            String jdbcTypeName = "org.springframework.jdbc.core.JdbcOperations";
            boolean hasJdbcOperations = ClassUtils.isPresent(jdbcTypeName, classLoader)
                    && beanFactory.getBeanNamesForType(
                            ClassUtils.resolveClassName(jdbcTypeName, classLoader), false, false).length > 0;
            if (!hasJdbcOperations) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "已开启 JDBC 审计持久化，但容器中不存在 JdbcOperations Bean",
                        "chaos.audit.jdbc.enabled=true，但类路径缺少 spring-jdbc 或未配置数据源创建 JdbcOperations，审计事件无法写入数据库",
                        "引入 spring-boot-starter-jdbc（或 com.chaos:chaos-mybatis-starter）并配置 spring.datasource.*，"
                                + "或将 chaos.audit.jdbc.enabled 设为 false 使用日志审计"));
            }
        };
    }

    /**
     * 注册可配置关键字的审计属性脱敏器。
     */
    @Bean
    @ConditionalOnMissingBean
    public AuditAttributeSanitizer auditAttributeSanitizer(
            ChaosAuditJdbcProperties properties, ChaosAuditProperties auditProperties) {
        return AuditPublishers.sanitizer(
                properties.getSensitiveKeywords(), properties.getMaskValue(), auditProperties.getSanitizer());
    }

    /**
     * 依赖 Jackson {@link ObjectMapper} 的 JDBC 审计发布器、查询仓储与过期清理装配（移入嵌套类避免类隔离崩溃，
     * 且未注册 {@code ObjectMapper} Bean 的非 Web 进程自动回退到默认 {@code ObjectMapper}）。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(1)
    @ConditionalOnClass({JdbcOperations.class, ObjectMapper.class, PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = "chaos.audit.jdbc", name = "enabled", havingValue = "true")
    static class JdbcAuditPersistenceConfiguration {

        /**
         * 注册 JDBC 审计事件发布器。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean(AuditEventPublisher.class)
        public AuditEventPublisher jdbcAuditEventPublisher(
                JdbcOperations jdbcOperations,
                ObjectProvider<ObjectMapper> objectMapperProvider,
                AuditAttributeSanitizer attributeSanitizer,
                ChaosAuditJdbcProperties properties,
                ChaosAuditProperties auditProperties,
                ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                ObjectProvider<ChaosMetrics> metricsProvider,
                ObjectProvider<IdGenerator> idGeneratorProvider) {
            IdGenerator idGenerator = properties.isApplicationGeneratedId() ? idGeneratorProvider.getIfAvailable() : null;
            if (properties.isApplicationGeneratedId() && idGenerator == null) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "审计应用主键生成器缺失", "chaos.audit.jdbc.application-generated-id=true，但没有 IdGenerator Bean",
                        "提供统一 IdGenerator Bean，或关闭 application-generated-id 并使用数据库生成主键"));
            }
            TransactionTemplate transactionTemplate = null;
            PlatformTransactionManager transactionManager = transactionManagerProvider.getIfUnique();
            if (properties.isIndependentTransaction() && transactionManager != null) {
                transactionTemplate = new TransactionTemplate(transactionManager);
                transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            }
            ObjectMapper objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new);
            // 落库失败、异步队列满时降级到日志发布器：审计表里缺的事件至少还能在日志里查到。
            LoggingAuditEventPublisher loggingFallback = new LoggingAuditEventPublisher(attributeSanitizer);
            JdbcAuditEventPublisher jdbcPublisher = new JdbcAuditEventPublisher(
                    jdbcOperations,
                    objectMapper,
                    properties.getTableName(),
                    properties.isFailFast(),
                    attributeSanitizer,
                    transactionTemplate,
                    idGenerator);
            jdbcPublisher.setFailureFallback(loggingFallback);
            return AuditPublishers.wrap(
                    jdbcPublisher, auditProperties, metricsProvider.getIfAvailable(), loggingFallback);
        }

        /**
         * 审计事件查询（登录日志、操作日志），表名与发布器一致。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean
        public JdbcAuditEventRepository jdbcAuditEventRepository(
                JdbcOperations jdbcOperations,
                ObjectProvider<ObjectMapper> objectMapperProvider,
                ChaosAuditJdbcProperties properties) {
            JdbcAuditEventRepository repository = new JdbcAuditEventRepository(
                    jdbcOperations,
                    objectMapperProvider.getIfAvailable(ObjectMapper::new),
                    properties.getTableName());
            repository.setTenantRequired(properties.isQueryTenantRequired());
            repository.setPagination(properties.getPagination());
            return repository;
        }

        /**
         * 配置了 {@code chaos.audit.jdbc.retention} 时定时清理过期审计事件；有分布式锁时同一时刻只有一个实例清理。
         */
        @Bean
        @ConditionalOnBean(JdbcAuditEventRepository.class)
        @ConditionalOnProperty(prefix = "chaos.audit.jdbc", name = "retention")
        @ConditionalOnMissingBean(name = "chaosAuditRetentionTask")
        public PeriodicTaskLifecycle chaosAuditRetentionTask(
                JdbcAuditEventRepository repository,
                ChaosAuditJdbcProperties properties,
                ObjectProvider<Clock> clock,
                ObjectProvider<DistributedLock> distributedLock) {
            AuditRetentionPurger purger = new AuditRetentionPurger(
                    repository,
                    properties.getRetention(),
                    properties.getCleanupBatchSize(),
                    clock.getIfAvailable(Clock::systemUTC));
            return new PeriodicTaskLifecycle(new PeriodicTask(
                    "audit-retention",
                    properties.getCleanupInterval(),
                    properties.getCleanupInterval(),
                    () -> {
                        int deleted = purger.purgeOnce();
                        if (deleted > 0) {
                            LOGGER.info("Purged {} expired audit event(s)", deleted);
                        }
                    },
                    distributedLock.getIfAvailable(),
                    properties.getCleanupInterval()));
        }
    }

    /**
     * 可选注册审计事件运维查询 Actuator 端点（默认关闭）。
     */
    @Configuration(proxyBeanMethods = false)
    @Order(2)
    @ConditionalOnClass({Endpoint.class, AuditEventsEndpoint.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.audit.jdbc.query-endpoint", name = "enabled", havingValue = "true")
    static class AuditEventsEndpointConfiguration {

        @Bean
        @ConditionalOnBean(JdbcAuditEventRepository.class)
        @ConditionalOnMissingBean
        AuditEventsEndpoint chaosAuditEventsEndpoint(JdbcAuditEventRepository repository) {
            return new AuditEventsEndpoint(repository);
        }
    }
}
