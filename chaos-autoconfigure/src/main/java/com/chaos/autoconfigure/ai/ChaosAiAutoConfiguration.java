package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModels;
import com.chaos.ai.audit.AuditAiCallListener;
import com.chaos.ai.micrometer.MicrometerAiCallListener;
import com.chaos.ai.redis.RedisTokenUsageStore;
import com.chaos.ai.support.AiCallListener;
import com.chaos.ai.support.InMemoryTokenUsageStore;
import com.chaos.ai.support.TokenQuota;
import com.chaos.ai.support.TokenUsageStore;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.autoconfigure.support.ProductionSafety;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 对话模型自动装配：按 {@code chaos.ai.providers} 与 {@code chaos.ai.models} 注册 {@link ChatModels}。
 *
 * <p>业务代码注入 {@link ChatModels}，按逻辑名称取模型（{@code chatModels.get("assistant")}），
 * 不直接依赖厂商。配置错误（引用了不存在的连接或模型、缺少地址或模型 ID）在启动时失败。</p>
 *
 * <ul>
 *     <li>存在 {@code MeterRegistry} 时记录调用次数、耗时与 token 用量指标。</li>
 *     <li>{@code chaos.ai.audit.enabled=true} 且存在 {@code AuditEventPublisher} 时写入调用审计。</li>
 *     <li>{@code chaos.ai.quota.enabled=true} 时按租户、用户限制每日 token；存在 {@code RedissonClient} 时用 Redis 计数。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfigurationV4",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "com.chaos.autoconfigure.audit.ChaosAuditAutoConfiguration"
})
@EnableConfigurationProperties(ChaosAiProperties.class)
@ConditionalOnClass(name = {"com.chaos.ai.ChatModels", "tools.jackson.databind.json.JsonMapper"})
public class ChaosAiAutoConfiguration {

    private static final String QUOTA_PREFIX = "chaos.ai.quota";

    /**
     * 注册全部逻辑模型。容器关闭时由 {@link ChatModels#close()} 释放连接池。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChatModels chaosChatModels(ChaosAiProperties properties, ObjectProvider<AiCallListener> listeners,
                                      ObjectProvider<TokenQuota> quota) {
        return ChaosChatModelsFactory.create(properties, listeners.orderedStream().toList(), quota.getIfAvailable());
    }

    /**
     * 每日 token 配额。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    public TokenQuota chaosAiTokenQuota(ChaosAiProperties properties, TokenUsageStore store,
                                        ObjectProvider<Clock> clock) {
        ChaosAiProperties.Quota quota = properties.getQuota();
        if (quota.getTenantDailyTokens() == null && quota.getUserDailyTokens() == null) {
            throw ChaosChatModelsFactory.invalid("chaos.ai.quota.enabled=true 但没有设置任何上限",
                    "tenant-daily-tokens 与 user-daily-tokens 都为空，配额不会生效",
                    "设置 chaos.ai.quota.tenant-daily-tokens 或 chaos.ai.quota.user-daily-tokens，或关闭 chaos.ai.quota.enabled");
        }
        return new TokenQuota(store, quota.getTenantDailyTokens(), quota.getUserDailyTokens(), quota.getKeyPrefix(),
                clock.getIfAvailable(Clock::systemUTC), quota.getZone() == null ? ZoneId.systemDefault()
                        : quota.getZone());
    }

    /**
     * 生产环境禁止通过明文 HTTP 把 API Key 发往公网地址，也禁止用进程内计数做配额。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosAiProductionSafetyVerifier")
    public SmartInitializingSingleton chaosAiProductionSafetyVerifier(ChaosAiProperties properties,
                                                                       Environment environment,
                                                                       ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            if (!ProductionSafety.isProductionEnvironment(environment)) {
                return;
            }
            ProductionSafety.report(environment, plaintextKeyViolations(properties));
            ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory, Map.of(
                    InMemoryTokenUsageStore.class.getName(),
                    "chaos-ai: token 配额使用进程内计数，多实例时配额会被放大、重启后清零；"
                            + "请引入 chaos-redis-starter 以使用 Redis 计数"));
        };
    }

    /**
     * 存在 {@code RedissonClient} 时用 Redis 共享配额计数。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.redisson.api.RedissonClient")
    @ConditionalOnBean(type = "org.redisson.api.RedissonClient")
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    static class RedisQuotaStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        TokenUsageStore chaosAiTokenUsageStore(RedissonClient redissonClient) {
            return new RedisTokenUsageStore(redissonClient);
        }
    }

    /**
     * 没有 Redis 时的进程内计数，只适用于单实例开发环境。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    static class InMemoryQuotaStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        TokenUsageStore chaosAiTokenUsageStore(ObjectProvider<Clock> clock) {
            return new InMemoryTokenUsageStore(clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * 调用指标。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean
        MicrometerAiCallListener chaosAiMetricsListener(MeterRegistry registry) {
            return new MicrometerAiCallListener(registry);
        }
    }

    /**
     * 调用审计。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.chaos.audit.AuditEventPublisher")
    @ConditionalOnBean(type = "com.chaos.audit.AuditEventPublisher")
    @ConditionalOnProperty(prefix = "chaos.ai.audit", name = "enabled", havingValue = "true")
    static class AuditConfiguration {

        @Bean
        @ConditionalOnMissingBean
        AuditAiCallListener chaosAiAuditListener(AuditEventPublisher publisher) {
            return new AuditAiCallListener(publisher);
        }
    }

    static List<String> plaintextKeyViolations(ChaosAiProperties properties) {
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, ChaosAiProperties.Provider> entry : properties.getProviders().entrySet()) {
            ChaosAiProperties.Provider provider = entry.getValue();
            URI baseUrl = provider.getBaseUrl();
            if (baseUrl == null || provider.getApiKey() == null || provider.getApiKey().isBlank()
                    || !"http".equalsIgnoreCase(baseUrl.getScheme()) || isInternalHost(baseUrl.getHost())) {
                continue;
            }
            violations.add("chaos-ai: chaos.ai.providers." + entry.getKey() + " 通过明文 HTTP 向 " + baseUrl.getHost()
                    + " 发送 API Key，请改用 https 地址");
        }
        return violations;
    }

    /**
     * 回环、内网 IP、单段主机名（Kubernetes Service 名）与 .local/.internal/.svc 域名视为内网。
     */
    static boolean isInternalHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equals(normalized) || !normalized.contains(".") && !normalized.contains(":")) {
            return true;
        }
        if (normalized.endsWith(".local") || normalized.endsWith(".internal") || normalized.endsWith(".svc")
                || normalized.endsWith(".svc.cluster.local")) {
            return true;
        }
        if (!normalized.matches("[0-9.]+") && !normalized.contains(":")) {
            return false;
        }
        try {
            InetAddress address = InetAddress.getByName(normalized);
            return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
