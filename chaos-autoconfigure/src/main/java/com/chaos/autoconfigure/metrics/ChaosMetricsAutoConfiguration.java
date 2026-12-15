package com.chaos.autoconfigure.metrics;

import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.trace.monitor.ChaosObservationFilter;
import com.chaos.trace.monitor.MicrometerChaosMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationRegistryCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 治理指标自动装配。
 *
 * <p>必须后于 Spring Boot 指标注册表自动装配执行（保证 {@link MeterRegistry} 已就绪），
 * 且先于 web、gateway、tenant、security、audit、cloud、mq、process 等自动装配执行，避免下游组件回退到空实现。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = {
                "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
                "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
                "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration"
        },
        before = {
                com.chaos.autoconfigure.web.ChaosWebAutoConfiguration.class,
                com.chaos.autoconfigure.web.reactive.ChaosWebReactiveAutoConfiguration.class,
                com.chaos.autoconfigure.gateway.ChaosGatewayAutoConfiguration.class,
                com.chaos.autoconfigure.tenant.ChaosTenantAutoConfiguration.class,
                com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration.class,
                com.chaos.autoconfigure.audit.ChaosAuditAutoConfiguration.class,
                com.chaos.autoconfigure.audit.jdbc.ChaosAuditJdbcAutoConfiguration.class,
                com.chaos.autoconfigure.cloud.ChaosCloudAutoConfiguration.class,
                com.chaos.autoconfigure.mq.ChaosMqOutboxAutoConfiguration.class,
                com.chaos.autoconfigure.process.ChaosProcessAutoConfiguration.class,
                com.chaos.autoconfigure.mybatis.ChaosMybatisAutoConfiguration.class,
                com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration.class
        })
public class ChaosMetricsAutoConfiguration {

    /**
     * 存在 Micrometer 注册表时上报真实指标。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "io.micrometer.core.instrument.MeterRegistry",
            "com.chaos.trace.monitor.MicrometerChaosMetrics"
    })
    static class MicrometerConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean(ChaosMetrics.class)
        ChaosMetrics chaosMetrics(MeterRegistry meterRegistry) {
            return new MicrometerChaosMetrics(meterRegistry);
        }
    }

    /**
     * 注册框架通用指标标签（覆盖网关、授权服务器、响应式服务及所有 Servlet 服务）。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "io.micrometer.core.instrument.MeterRegistry",
            "org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer"
    })
    static class CommonTagsConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosMeterRegistryCustomizer")
        MeterRegistryCustomizer<MeterRegistry> chaosMeterRegistryCustomizer() {
            return registry -> registry.config().commonTags("framework", "chaos");
        }
    }

    /**
     * 注册 Micrometer Observation 统一过滤器，将请求上下文标签桥接至全栈观测埋点。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "io.micrometer.observation.ObservationRegistry",
            "org.springframework.boot.micrometer.observation.autoconfigure.ObservationRegistryCustomizer",
            "com.chaos.trace.monitor.ChaosObservationFilter"
    })
    static class ObservationConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "chaosObservationRegistryCustomizer")
        ObservationRegistryCustomizer<ObservationRegistry> chaosObservationRegistryCustomizer() {
            return registry -> registry.observationConfig().observationFilter(new ChaosObservationFilter());
        }
    }

    /**
     * 没有 Micrometer 时注册空实现。
     */
    @Bean
    @ConditionalOnMissingBean(ChaosMetrics.class)
    public ChaosMetrics noopChaosMetrics() {
        return NoopChaosMetrics.instance();
    }
}
