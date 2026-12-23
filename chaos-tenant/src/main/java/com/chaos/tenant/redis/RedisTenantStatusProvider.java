package com.chaos.tenant.redis;

import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 从 Redis 读取租户状态，由租户中心（例如 IAM）负责写入。
 *
 * <p>值为 {@code {"status":"ACTIVE","isolationMode":"SHARED_SCHEMA"}} 形状的 JSON，其他字段忽略。没有记录、
 * 内容无法识别或 Redis 不可用时返回 {@link TenantStatus#UNKNOWN}，是否放行由 {@code chaos.tenant.fail-closed} 决定；
 * Redis 读取失败不缓存，恢复后立即生效。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class RedisTenantStatusProvider implements TenantStatusProvider {

    private static final Logger log = LoggerFactory.getLogger(RedisTenantStatusProvider.class);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StringRedisTemplate redisTemplate;

    private final String keyPrefix;

    private final Cache<String, TenantDescriptor> cache;

    /**
     * 创建提供者。
     *
     * @param redisTemplate Redis 客户端
     * @param keyPrefix 租户状态的 key 前缀，后接租户 ID
     * @param cacheTtl 本地缓存时长，决定租户停用后最多多久生效
     * @param cacheMaxSize 最多缓存的租户数
     */
    public RedisTenantStatusProvider(StringRedisTemplate redisTemplate, String keyPrefix, Duration cacheTtl,
            int cacheMaxSize) {
        if (keyPrefix == null || keyPrefix.isBlank()) {
            throw new IllegalArgumentException("tenant status key prefix must not be blank (chaos.tenant.redis-status.key-prefix)");
        }
        if (cacheTtl == null || cacheTtl.isNegative() || cacheTtl.isZero()) {
            throw new IllegalArgumentException("tenant status cache ttl must be positive");
        }
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix;
        this.cache = Caffeine.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(cacheMaxSize)
                .build();
    }

    @Override
    public TenantDescriptor get(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return TenantDescriptor.unknown(tenantId);
        }
        try {
            // 加载抛出异常时 Caffeine 不写入缓存；同一租户的并发未命中只读一次 Redis
            return cache.get(tenantId, this::load);
        } catch (RuntimeException ex) {
            log.warn("Reading tenant descriptor failed, treating tenant {} as UNKNOWN: {}", tenantId, ex.toString());
            return TenantDescriptor.unknown(tenantId);
        }
    }

    private TenantDescriptor load(String tenantId) {
        return parse(tenantId, redisTemplate.opsForValue().get(keyPrefix + tenantId));
    }

    static TenantDescriptor parse(String tenantId, String json) {
        if (json == null || json.isBlank()) {
            return TenantDescriptor.unknown(tenantId);
        }
        JsonNode node;
        try {
            node = JSON.readTree(json);
        } catch (JacksonException ex) {
            log.error("Tenant descriptor of {} is not valid JSON, treating it as UNKNOWN", tenantId);
            return TenantDescriptor.unknown(tenantId);
        }
        return new TenantDescriptor(
                tenantId,
                enumValue(TenantStatus.class, node.path("status"), TenantStatus.UNKNOWN),
                TenantPlan.empty(),
                enumValue(TenantIsolationMode.class, node.path("isolationMode"), TenantIsolationMode.SHARED_SCHEMA));
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, JsonNode node, E fallback) {
        if (!node.isString()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, node.stringValue());
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
