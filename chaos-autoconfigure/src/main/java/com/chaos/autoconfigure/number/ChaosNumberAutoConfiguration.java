package com.chaos.autoconfigure.number;

import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.schedule.PeriodicTask;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.core.number.InMemorySequenceStore;
import com.chaos.core.number.SequenceStore;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.number.RedisSequenceStore;
import com.chaos.service.number.JdbcSequenceStore;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 业务单号生成器自动装配。计数器存储由 {@code chaos.number.store} 选择；选择的存储缺少基础设施时启动失败并说明原因。
 *
 * <p>仅当配置了 {@code chaos.number.rules.*} 或显式指定了 {@code chaos.number.store} 时才启用，
 * 避免未使用业务单号的服务（如网关、授权中心）在生产模式因默认内存计数器被误拦。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.metrics.ChaosMetricsAutoConfiguration",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration"
})
@ConditionalOnClass(name = "com.chaos.core.number.BusinessNumberGenerator")
@Conditional(ChaosNumberAutoConfiguration.OnNumberConfiguredCondition.class)
@EnableConfigurationProperties(ChaosNumberProperties.class)
public class ChaosNumberAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosNumberAutoConfiguration.class);

    /**
     * 仅在应用实际配置了单号规则或显式选择了计数器存储时启用自动装配。
     */
    static final class OnNumberConfiguredCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String store = context.getEnvironment().getProperty("chaos.number.store");
            if (store != null && !store.isBlank()) {
                return ConditionOutcome.match("chaos.number.store is configured");
            }
            Map<String, Object> rules = Binder.get(context.getEnvironment())
                    .bind("chaos.number.rules", Bindable.mapOf(String.class, Object.class))
                    .orElse(Map.of());
            if (!rules.isEmpty()) {
                return ConditionOutcome.match("chaos.number.rules is configured");
            }
            return ConditionOutcome.noMatch("neither chaos.number.rules nor chaos.number.store is configured");
        }
    }

    /**
     * 注册单号生成器。
     */
    @Bean
    @ConditionalOnMissingBean
    public BusinessNumberGenerator businessNumberGenerator(ChaosNumberProperties properties,
            ObjectProvider<SequenceStore> sequenceStore, ObjectProvider<Clock> clock,
            ObjectProvider<ChaosMetrics> metrics, Environment environment) {
        SequenceStore store = sequenceStore.getIfAvailable();
        if (store == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "业务单号计数器存储不可用：chaos.number.store=" + properties.getStore().name().toLowerCase(),
                    "redis 需要 chaos-redis-starter 与 Redis 连接；jdbc 需要 DataSource、事务管理器与 chaos-service",
                    "引入对应依赖并配置连接，或改为可用的存储"));
        }
        boolean zoneUnset = properties.getZone() == null || properties.getZone().isBlank();
        ZoneId zone = zoneUnset ? ZoneId.systemDefault() : ZoneId.of(properties.getZone());
        if (zoneUnset && ProductionSafety.isProductionEnvironment(environment)) {
            // 默认跟随 JVM 时区（保持兼容）；容器镜像常为 UTC，多实例时区不一致时日期段与按日/月重置周期会错位。
            LOGGER.warn("chaos.number.zone is not set; business numbers use the JVM default time zone {}. "
                    + "Set chaos.number.zone (e.g. Asia/Shanghai) so every instance cuts dates and reset periods "
                    + "in the same zone.", zone);
        }
        return new BusinessNumberGenerator(properties.toRules(), store, clock.getIfAvailable(Clock::systemUTC), zone,
                metrics.getIfAvailable());
    }

    /**
     * 内存计数器，仅开发。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "chaos.number", name = "store", havingValue = "memory", matchIfMissing = true)
    static class MemoryStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(SequenceStore.class)
        @UnsafeForProduction(value = InMemorySequenceStore.class,
                message = "chaos-number: 生产环境不能使用内存计数器，重启或多实例会产生重复单号，请设置 chaos.number.store=redis 或 jdbc")
        InMemorySequenceStore inMemorySequenceStore() {
            return new InMemorySequenceStore();
        }
    }

    /**
     * Redis 计数器。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({StringRedisTemplate.class, RedisSequenceStore.class, RedisKeyPrefix.class})
    @ConditionalOnProperty(prefix = "chaos.number", name = "store", havingValue = "redis")
    static class RedisStoreConfiguration {

        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(SequenceStore.class)
        RedisSequenceStore redisSequenceStore(StringRedisTemplate stringRedisTemplate,
                ObjectProvider<RedisKeyPrefix> redisKeyPrefix) {
            RedisKeyPrefix prefix = redisKeyPrefix.getIfAvailable();
            return new RedisSequenceStore(stringRedisTemplate, prefix == null ? "" : prefix.value());
        }
    }

    /**
     * 数据库号段计数器。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, JdbcSequenceStore.class, TransactionTemplate.class})
    @ConditionalOnProperty(prefix = "chaos.number", name = "store", havingValue = "jdbc")
    static class JdbcStoreConfiguration {

        @Bean
        @ConditionalOnBean({JdbcOperations.class, PlatformTransactionManager.class})
        @ConditionalOnMissingBean(SequenceStore.class)
        JdbcSequenceStore jdbcSequenceStore(JdbcOperations jdbcOperations, PlatformTransactionManager transactionManager,
                ChaosNumberProperties properties) {
            return new JdbcSequenceStore(jdbcOperations, new TransactionTemplate(transactionManager),
                    properties.getJdbc().getTableName(), properties.getJdbc().getStep());
        }

        /**
         * 配置了 {@code chaos.number.jdbc.retention} 时定时清理历史周期记录；有分布式锁时同一时刻只有一个实例清理。
         */
        @Bean
        @ConditionalOnBean(JdbcSequenceStore.class)
        @ConditionalOnProperty(prefix = "chaos.number.jdbc", name = "retention")
        @ConditionalOnMissingBean(name = "chaosNumberRetentionTask")
        PeriodicTaskLifecycle chaosNumberRetentionTask(JdbcSequenceStore sequenceStore,
                ChaosNumberProperties properties, ObjectProvider<Clock> clockProvider,
                ObjectProvider<DistributedLock> distributedLock) {
            ChaosNumberProperties.Jdbc jdbc = properties.getJdbc();
            ZoneId zone = properties.getZone() == null || properties.getZone().isBlank()
                    ? ZoneId.systemDefault() : ZoneId.of(properties.getZone());
            Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
            return new PeriodicTaskLifecycle(new PeriodicTask(
                    "number-retention",
                    jdbc.getCleanupInterval(),
                    jdbc.getCleanupInterval(),
                    () -> {
                        LocalDate cutoff = LocalDate.ofInstant(clock.instant().minus(jdbc.getRetention()), zone);
                        int deleted = sequenceStore.purgeExpiredPeriods(cutoff, jdbc.getCleanupBatchSize());
                        if (deleted > 0) {
                            LOGGER.info("Purged {} expired business number period(s) before {}", deleted, cutoff);
                        }
                    },
                    distributedLock.getIfAvailable(),
                    jdbc.getCleanupInterval()));
        }
    }
}
