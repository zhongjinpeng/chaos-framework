package com.chaos.autoconfigure.tenant;

import com.chaos.tenant.access.ConfigurableTenantAccessAuthorizer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.Ordered;
import org.springframework.validation.annotation.Validated;

/**
 * 租户治理配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.tenant")
public class ChaosTenantProperties {

    /**
     * 是否启用租户治理自动装配。
     */
    private boolean enabled = true;

    /**
     * 租户状态未知、缺失或不可访问时是否拒绝请求。
     */
    private boolean failClosed = true;

    /**
     * 平台租户标识；配置为非空白值时自动注册 {@code PlatformTenantContext} 与基于策略映射的
     * {@code ConfigurableTenantAccessAuthorizer}，替代默认的套餐配额判定器。
     */
    private String platformTenantId = "";

    /**
     * 业务服务端（Servlet 或 WebFlux，网关除外）租户状态校验过滤器配置。
     */
    @Valid
    @NotNull(message = "chaos.tenant.filter must not be null")
    private Filter filter = new Filter();

    /**
     * 基于 {@code @RequireTenantAccess} 的接口租户访问策略配置。
     */
    @Valid
    @NotNull(message = "chaos.tenant.policy must not be null")
    private Policy policy = new Policy();

    /**
     * 从 Redis 读取租户状态的配置。
     */
    @Valid
    @NotNull(message = "chaos.tenant.redis-status must not be null")
    private RedisStatus redisStatus = new RedisStatus();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isFailClosed() {
        return failClosed;
    }

    public void setFailClosed(boolean failClosed) {
        this.failClosed = failClosed;
    }

    public String getPlatformTenantId() {
        return platformTenantId;
    }

    public void setPlatformTenantId(String platformTenantId) {
        this.platformTenantId = platformTenantId == null ? "" : platformTenantId.trim();
    }

    public Filter getFilter() {
        return filter;
    }

    public void setFilter(Filter filter) {
        this.filter = filter == null ? new Filter() : filter;
    }

    public Policy getPolicy() {
        return policy;
    }

    public void setPolicy(Policy policy) {
        this.policy = policy == null ? new Policy() : policy;
    }

    public RedisStatus getRedisStatus() {
        return redisStatus;
    }

    public void setRedisStatus(RedisStatus redisStatus) {
        this.redisStatus = redisStatus == null ? new RedisStatus() : redisStatus;
    }

    /**
     * 从 Redis 读取租户状态的配置，状态由租户中心写入。
     */
    public static class RedisStatus {

        /**
         * 是否从 Redis 读取租户状态，替代默认的空实现。
         */
        private boolean enabled = false;

        /**
         * 租户状态的 key 前缀，后接租户 ID；启用时必填，须与租户中心写入的一致，不受 {@code chaos.redis.key-prefix} 影响。
         */
        private String keyPrefix = "";

        /**
         * 本地缓存时长，决定租户停用后最多多久生效。
         */
        @NotNull(message = "chaos.tenant.redis-status.cache-ttl must not be null")
        private Duration cacheTtl = Duration.ofSeconds(30);

        /**
         * 每个实例最多缓存的租户数。
         */
        @Positive(message = "chaos.tenant.redis-status.cache-max-size must be positive")
        private int cacheMaxSize = 10_000;

        /**
         * Redis 读取失败时沿用最近一次已知状态的最长时间，避免 Redis 抖动让全平台请求被拒绝；设为 0 不沿用。
         * 没有可沿用的值时返回 503 而不是 403。
         */
        @NotNull(message = "chaos.tenant.redis-status.stale-if-error-ttl must not be null")
        private Duration staleIfErrorTtl = Duration.ofMinutes(10);

        /**
         * 是否订阅失效通知。租户中心写入新状态后向频道发布租户 ID，各实例立即清掉本地缓存，不必等 cache-ttl 过期。
         */
        private boolean invalidationEnabled = true;

        /**
         * 失效通知的 Redis 频道，须与租户中心发布时使用的一致，不受 {@code chaos.redis.key-prefix} 影响。
         */
        @NotBlank(message = "chaos.tenant.redis-status.invalidation-channel must not be blank")
        private String invalidationChannel = "chaos:tenant:status:invalidate";

        public Duration getStaleIfErrorTtl() {
            return staleIfErrorTtl;
        }

        public void setStaleIfErrorTtl(Duration staleIfErrorTtl) {
            this.staleIfErrorTtl = staleIfErrorTtl;
        }

        public boolean isInvalidationEnabled() {
            return invalidationEnabled;
        }

        public void setInvalidationEnabled(boolean invalidationEnabled) {
            this.invalidationEnabled = invalidationEnabled;
        }

        public String getInvalidationChannel() {
            return invalidationChannel;
        }

        public void setInvalidationChannel(String invalidationChannel) {
            this.invalidationChannel = invalidationChannel;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }

        public Duration getCacheTtl() {
            return cacheTtl;
        }

        public void setCacheTtl(Duration cacheTtl) {
            this.cacheTtl = cacheTtl;
        }

        public int getCacheMaxSize() {
            return cacheMaxSize;
        }

        public void setCacheMaxSize(int cacheMaxSize) {
            this.cacheMaxSize = cacheMaxSize;
        }
    }

    /**
     * 租户状态校验过滤器配置，Servlet 与 WebFlux 业务服务共用（应用只会运行其中一种栈）。
     */
    public static class Filter {

        /**
         * 是否在业务服务中启用租户状态校验过滤器（Servlet 注册 {@code TenantAccessServletFilter}，
         * WebFlux 注册响应式过滤器；网关使用 {@code chaos.gateway.tenant.*}）。
         *
         * <p>默认关闭；启用前需要接入真实的 TenantStatusProvider，并确认租户 ID 来自认证结果。</p>
         */
        private boolean enabled = false;

        /**
         * 不校验租户的路径（Ant 风格），例如 {@code /actuator/**}、登录接口。
         */
        private List<String> excludePaths = new ArrayList<>(List.of("/actuator/**", "/error"));

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public List<String> getExcludePaths() {
            return excludePaths;
        }

        public void setExcludePaths(List<String> excludePaths) {
            this.excludePaths = excludePaths == null ? new ArrayList<>() : excludePaths;
        }
    }

    /**
     * 接口级 {@code @RequireTenantAccess} 策略校验与拦截器配置。
     */
    public static class Policy {

        /**
         * 是否强制拒绝不满足策略的请求；未配置（{@code null}）时沿用 {@code chaos.tenant.fail-closed}。
         * 关闭时仅记录拒绝告警日志并放行，用于灰度迁移期观察。
         */
        private Boolean enforce;

        /**
         * MVC 策略拦截器顺序，默认为 {@link Ordered#HIGHEST_PRECEDENCE} 以尽量早于业务拦截器执行。
         */
        private int interceptorOrder = Ordered.HIGHEST_PRECEDENCE;

        /**
         * 策略拒绝时抛出的自定义业务错误码（例如 {@code COMMON_TENANT_ACCESS_FORBIDDEN}）；
         * 留空时默认使用框架内置的 {@code COMMON_FORBIDDEN}。
         */
        private String deniedErrorCode = "";

        /**
         * 策略拒绝时的默认提示文案；仅在配置了 {@code denied-error-code} 且本项非空时生效。
         */
        private String deniedMessage = "";

        /**
         * 策略名到 {@link ConfigurableTenantAccessAuthorizer.PolicyKind} 的映射表；
         * 仅在配置了 {@code chaos.tenant.platform-tenant-id} 时生效。留空时默认提供
         * {@code PLATFORM}/{@code ORGANIZATION}/{@code SHARED}/{@code PUBLIC} 四项标准映射。
         * YAML 中包含大写与下划线的键名建议使用方括号包裹（如 {@code "[PUBLIC_READ]": SHARED}）以保持原样。
         */
        private Map<String, ConfigurableTenantAccessAuthorizer.PolicyKind> mappings = new LinkedHashMap<>();

        public Boolean getEnforce() {
            return enforce;
        }

        public void setEnforce(Boolean enforce) {
            this.enforce = enforce;
        }

        /**
         * 返回实际生效的策略强制开关：显式配置 {@code enforce} 优先，否则沿用全局 {@code failClosed}。
         *
         * @param failClosed 全局 fail-closed 开关
         * @return 是否强制拒绝
         */
        public boolean effectiveEnforce(boolean failClosed) {
            return enforce != null ? enforce : failClosed;
        }

        public int getInterceptorOrder() {
            return interceptorOrder;
        }

        public void setInterceptorOrder(int interceptorOrder) {
            this.interceptorOrder = interceptorOrder;
        }

        public String getDeniedErrorCode() {
            return deniedErrorCode;
        }

        public void setDeniedErrorCode(String deniedErrorCode) {
            this.deniedErrorCode = deniedErrorCode == null ? "" : deniedErrorCode.trim();
        }

        public String getDeniedMessage() {
            return deniedMessage;
        }

        public void setDeniedMessage(String deniedMessage) {
            this.deniedMessage = deniedMessage == null ? "" : deniedMessage.trim();
        }

        public Map<String, ConfigurableTenantAccessAuthorizer.PolicyKind> getMappings() {
            return mappings;
        }

        public void setMappings(Map<String, ConfigurableTenantAccessAuthorizer.PolicyKind> mappings) {
            this.mappings = mappings == null ? new LinkedHashMap<>() : new LinkedHashMap<>(mappings);
        }

        /**
         * 返回生效的策略映射表：已配置自定义映射时原样返回，否则返回四项标准默认映射。
         *
         * @return 不可变策略映射表
         */
        public Map<String, ConfigurableTenantAccessAuthorizer.PolicyKind> effectiveMappings() {
            if (mappings.isEmpty()) {
                return Map.of(
                        "PLATFORM", ConfigurableTenantAccessAuthorizer.PolicyKind.PLATFORM,
                        "ORGANIZATION", ConfigurableTenantAccessAuthorizer.PolicyKind.ORGANIZATION,
                        "SHARED", ConfigurableTenantAccessAuthorizer.PolicyKind.SHARED,
                        "PUBLIC", ConfigurableTenantAccessAuthorizer.PolicyKind.PUBLIC);
            }
            Map<String, ConfigurableTenantAccessAuthorizer.PolicyKind> cleaned = new LinkedHashMap<>();
            mappings.forEach((key, value) -> {
                if (key != null && !key.isBlank() && value != null) {
                    cleaned.put(key.trim(), value);
                }
            });
            return Map.copyOf(cleaned);
        }
    }
}
