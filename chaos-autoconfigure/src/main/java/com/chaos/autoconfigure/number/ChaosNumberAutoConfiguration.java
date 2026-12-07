package com.chaos.autoconfigure.number;

import com.chaos.autoconfigure.support.UnsafeForProduction;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.core.number.InMemorySequenceStore;
import com.chaos.core.number.SequenceStore;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.number.RedisSequenceStore;
import com.chaos.service.number.JdbcSequenceStore;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 业务单号生成器自动装配。计数器存储由 {@code chaos.number.store} 选择；选择的存储缺少基础设施时启动失败并说明原因。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.metrics.ChaosMetricsAutoConfiguration",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration"
})
@ConditionalOnClass(name = "com.chaos.core.number.BusinessNumberGenerator")
@EnableConfigurationProperties(ChaosNumberProperties.class)
public class ChaosNumberAutoConfiguration {

    /**
     * 注册单号生成器。
     */
    @Bean
    @ConditionalOnMissingBean
    public BusinessNumberGenerator businessNumberGenerator(ChaosNumberProperties properties,
            ObjectProvider<SequenceStore> sequenceStore, ObjectProvider<Clock> clock,
            ObjectProvider<ChaosMetrics> metrics) {
        SequenceStore store = sequenceStore.getIfAvailable();
        if (store == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "业务单号计数器存储不可用：chaos.number.store=" + properties.getStore().name().toLowerCase(),
                    "redis 需要 chaos-redis-starter 与 Redis 连接；jdbc 需要 DataSource、事务管理器与 chaos-service",
                    "引入对应依赖并配置连接，或改为可用的存储"));
        }
        ZoneId zone = properties.getZone() == null || properties.getZone().isBlank()
                ? ZoneId.systemDefault() : ZoneId.of(properties.getZone());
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
    }
}
