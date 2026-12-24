package com.chaos.autoconfigure.redis;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Redis starter 配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.redis")
public class ChaosRedisProperties {

    /**
     * 幂等、分布式锁、限流、缓存 key、布隆过滤器和延迟队列的统一 key 前缀。
     *
     * <p>多个服务共用同一个 Redis 时强烈建议设置为应用名（例如 {@code ${spring.application.name}}），
     * 否则同名 key 会互相冲突。默认空字符串；修改前缀后旧 key 不再生效，
     * 请在发布窗口内评估锁互斥和延迟队列存量数据。JWT 黑名单需要跨服务共享，不受该前缀影响。</p>
     */
    private String keyPrefix = "";

    /**
     * 是否开启缓存 key 的多租户作用域隔离（默认开启）。对 CacheKeyStrategy、两级缓存和未开两级缓存时的
     * Spring Cache RedisCacheManager 都生效；生产模式下关闭需要具名放行 redis-tenant-isolation-disabled。
     */
    private boolean tenantIsolationEnabled = true;

    /**
     * RedisJsonOperations 默认 Bean 的 key 规则。
     */
    private Json json = new Json();

    public Json getJson() {
        return json;
    }

    public void setJson(Json json) {
        this.json = json == null ? new Json() : json;
    }

    /**
     * RedisJsonOperations 默认 Bean 的 key 规则。两项默认关闭以保持已有 key 可读；在已有数据的服务上开启后，
     * 旧 key 不再被读到，需要先迁移或等它们过期。
     */
    public static class Json {

        /**
         * 是否给 RedisJsonOperations 默认 Bean 的 key 加上 chaos.redis.key-prefix。
         */
        private boolean keyPrefixEnabled = false;

        /**
         * 是否让 RedisJsonOperations 默认 Bean 的 key 带租户段（t:<租户 ID>:，没有租户上下文时为 global:）。
         */
        private boolean tenantScoped = false;

        public boolean isKeyPrefixEnabled() {
            return keyPrefixEnabled;
        }

        public void setKeyPrefixEnabled(boolean keyPrefixEnabled) {
            this.keyPrefixEnabled = keyPrefixEnabled;
        }

        public boolean isTenantScoped() {
            return tenantScoped;
        }

        public void setTenantScoped(boolean tenantScoped) {
            this.tenantScoped = tenantScoped;
        }
    }

    /**
     * 跨租户全局共享的缓存命名空间白名单（例如公共字典、行政区划等不区分租户的缓存名）。
     */
    private Set<String> globalCacheNames = new LinkedHashSet<>();

    /**
     * Caffeine（L1）+ Redis（L2）两级缓存配置。
     */
    @Valid
    @NotNull(message = "chaos.redis.two-level-cache must not be null")
    private TwoLevelCache twoLevelCache = new TwoLevelCache();

    /**
     * Redis 序列化安全配置。
     */
    @Valid
    @NotNull(message = "chaos.redis.serializer must not be null")
    private Serializer serializer = new Serializer();

    public String getKeyPrefix() {
        return keyPrefix;
    }

    public void setKeyPrefix(String keyPrefix) {
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
    }

    public boolean isTenantIsolationEnabled() {
        return tenantIsolationEnabled;
    }

    public void setTenantIsolationEnabled(boolean tenantIsolationEnabled) {
        this.tenantIsolationEnabled = tenantIsolationEnabled;
    }

    public Set<String> getGlobalCacheNames() {
        return globalCacheNames;
    }

    public void setGlobalCacheNames(Set<String> globalCacheNames) {
        this.globalCacheNames = globalCacheNames == null ? new LinkedHashSet<>() : new LinkedHashSet<>(globalCacheNames);
    }

    public TwoLevelCache getTwoLevelCache() {
        return twoLevelCache;
    }

    public void setTwoLevelCache(TwoLevelCache twoLevelCache) {
        this.twoLevelCache = twoLevelCache == null ? new TwoLevelCache() : twoLevelCache;
    }

    public Serializer getSerializer() {
        return serializer;
    }

    public void setSerializer(Serializer serializer) {
        this.serializer = serializer == null ? new Serializer() : serializer;
    }

    /**
     * Redis 序列化安全白名单配置。
     */
    public static class Serializer {

        /**
         * 业务方额外允许 {@code SafeJacksonRedisSerializer} 多态反序列化的包前缀或全限定类名白名单
         * （默认已放行 JDK 安全值类型与 {@code com.chaos.}，业务自定义包如 {@code com.acme.mall.} 应在此配置）。
         */
        private Set<String> allowedPackages = new LinkedHashSet<>();

        public Set<String> getAllowedPackages() {
            return allowedPackages;
        }

        public void setAllowedPackages(Set<String> allowedPackages) {
            this.allowedPackages = allowedPackages == null ? new LinkedHashSet<>() : new LinkedHashSet<>(allowedPackages);
        }
    }

    /**
     * 本地 Caffeine + Redis 两级缓存配置。
     */
    public static class TwoLevelCache {

        /**
         * 是否启用 Caffeine（L1）+ Redis（L2）两级缓存。默认关闭，需显式开启。
         */
        private boolean enabled;

        /**
         * 每个缓存命名空间在本地 L1（Caffeine）中保留的最大条目数。
         */
        @Min(value = 1, message = "chaos.redis.two-level-cache.l1-max-size must be >= 1")
        private long l1MaxSize = 10_000;

        /**
         * 本地 L1（Caffeine）条目的写入过期时间。
         */
        @NotNull(message = "chaos.redis.two-level-cache.l1-ttl must not be null")
        private Duration l1Ttl = Duration.ofMinutes(5);

        /**
         * 共享 L2（Redis）条目的默认过期时间。
         */
        @NotNull(message = "chaos.redis.two-level-cache.l2-ttl must not be null")
        private Duration l2Ttl = Duration.ofMinutes(30);

        /**
         * 缓存空值占位符的独立短过期时间（默认 30 秒），避免使用长 {@code l2-ttl} 导致新增数据长时间不可见。
         */
        @NotNull(message = "chaos.redis.two-level-cache.null-value-ttl must not be null")
        private Duration nullValueTtl = Duration.ofSeconds(30);

        /**
         * L2 过期时间随机抖动比例（范围 {@code 0.0} 至 {@code 0.5}，默认 {@code 0.10} 即 ±10%），防止大批量 key 同秒集中过期引发缓存雪崩。
         */
        private double l2TtlJitterFactor = 0.10;

        /**
         * 是否缓存 {@code null} 查询结果以防止缓存穿透。
         */
        private boolean cacheNullValues = true;

        /**
         * 是否开启按 key 分段单飞加载以防止热点缓存击穿。
         */
        private boolean singleFlight = true;

        /**
         * 是否通过 Redis Pub/Sub 向同应用其他实例广播 L1 本地缓存失效通知。
         */
        private boolean broadcastInvalidation = true;

        /**
         * 两级缓存跨实例 L1 失效广播使用的 Redis Pub/Sub 通道名（配置 {@code chaos.redis.key-prefix} 时自动叠加前缀）。
         */
        @NotBlank(message = "chaos.redis.two-level-cache.invalidation-topic must not be blank")
        private String invalidationTopic = "chaos:cache:invalidation";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getL1MaxSize() {
            return l1MaxSize;
        }

        public void setL1MaxSize(long l1MaxSize) {
            this.l1MaxSize = l1MaxSize;
        }

        public Duration getL1Ttl() {
            return l1Ttl;
        }

        public void setL1Ttl(Duration l1Ttl) {
            this.l1Ttl = l1Ttl == null ? Duration.ofMinutes(5) : l1Ttl;
        }

        public Duration getL2Ttl() {
            return l2Ttl;
        }

        public void setL2Ttl(Duration l2Ttl) {
            this.l2Ttl = l2Ttl == null ? Duration.ofMinutes(30) : l2Ttl;
        }

        public Duration getNullValueTtl() {
            return nullValueTtl;
        }

        public void setNullValueTtl(Duration nullValueTtl) {
            this.nullValueTtl = (nullValueTtl == null || nullValueTtl.isZero() || nullValueTtl.isNegative())
                    ? Duration.ofSeconds(30)
                    : nullValueTtl;
        }

        public double getL2TtlJitterFactor() {
            return l2TtlJitterFactor;
        }

        public void setL2TtlJitterFactor(double l2TtlJitterFactor) {
            this.l2TtlJitterFactor = Math.max(0.0, Math.min(0.5, l2TtlJitterFactor));
        }

        public boolean isCacheNullValues() {
            return cacheNullValues;
        }

        public void setCacheNullValues(boolean cacheNullValues) {
            this.cacheNullValues = cacheNullValues;
        }

        public boolean isSingleFlight() {
            return singleFlight;
        }

        public void setSingleFlight(boolean singleFlight) {
            this.singleFlight = singleFlight;
        }

        public boolean isBroadcastInvalidation() {
            return broadcastInvalidation;
        }

        public void setBroadcastInvalidation(boolean broadcastInvalidation) {
            this.broadcastInvalidation = broadcastInvalidation;
        }

        public String getInvalidationTopic() {
            return invalidationTopic;
        }

        public void setInvalidationTopic(String invalidationTopic) {
            this.invalidationTopic = (invalidationTopic == null || invalidationTopic.isBlank())
                    ? "chaos:cache:invalidation"
                    : invalidationTopic.trim();
        }
    }
}
