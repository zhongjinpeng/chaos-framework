package com.chaos.autoconfigure.number;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.chaos.autoconfigure.diagnostics.ChaosDiagnosticsAutoConfiguration;
import com.chaos.core.number.BusinessNumberGenerator;
import com.chaos.redis.number.RedisSequenceStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 业务单号自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosNumberAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosNumberAutoConfiguration.class))
            .withPropertyValues("chaos.number.zone=Asia/Shanghai",
                    "chaos.number.rules.order.prefix=ORD",
                    "chaos.number.rules.order.sequence-length=4");

    @Test
    void shouldGenerateNumbersFromConfiguredRules() {
        contextRunner.run(context -> assertThat(context.getBean(BusinessNumberGenerator.class).next("order", "t1"))
                .startsWith("ORD").endsWith("0001").hasSize(15));
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldUseRedisWhenConfigured() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(values);
        when(values.increment(anyString())).thenReturn(42L);
        contextRunner.withPropertyValues("chaos.number.store=redis")
                .withBean(StringRedisTemplate.class, () -> redisTemplate)
                .run(context -> {
                    assertThat(context).hasSingleBean(RedisSequenceStore.class);
                    assertThat(context.getBean(BusinessNumberGenerator.class).next("order", "t1")).endsWith("0042");
                });
    }

    @Test
    void shouldExplainMissingInfrastructureAndRejectMemoryInProduction() {
        contextRunner.withPropertyValues("chaos.number.store=redis")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("chaos.number.store=redis"));
        // 未配置单号规则且未指定存储时不应在生产模式误拦（如网关、授权中心）。
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ChaosNumberAutoConfiguration.class,
                        ChaosDiagnosticsAutoConfiguration.class))
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(BusinessNumberGenerator.class);
                });
        // 配置了单号规则但仍使用内存计数器时，生产模式必须阻断启动。
        contextRunner
                .withConfiguration(AutoConfigurations.of(ChaosDiagnosticsAutoConfiguration.class))
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("inMemorySequenceStore"));
    }

    @Test
    void shouldRegisterRetentionTaskOnlyWhenConfigured() {
        ApplicationContextRunner jdbc = contextRunner.withPropertyValues("chaos.number.store=jdbc")
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
        jdbc.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("chaosNumberRetentionTask"));
        jdbc.withPropertyValues("chaos.number.jdbc.retention=90d")
                .run(context -> assertThat(context).hasNotFailed().hasBean("chaosNumberRetentionTask"));
        jdbc.withPropertyValues("chaos.number.jdbc.retention=1h")
                .run(context -> assertThat(context).hasFailed());
    }
}
