package com.chaos.tenant.redis;

import com.chaos.core.context.ContextIdentifiers;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.TenantIsolationMode;
import com.chaos.tenant.TenantPlan;
import com.chaos.tenant.TenantStatus;
import com.chaos.tenant.TenantStatusProvider;
import com.chaos.tenant.TenantStatusUnavailableException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 从 Redis 读取租户状态与套餐，由租户中心（例如 IAM）负责写入。
 *
 * <p>值为 JSON，未列出的字段忽略：</p>
 * <pre>{@code
 * {
 *   "status": "ACTIVE",
 *   "isolationMode": "SHARED_SCHEMA",
 *   "plan": {
 *     "code": "pro",
 *     "name": "专业版",
 *     "expiresAt": "2027-01-01T00:00:00Z",
 *     "quotas": {"users": 200, "export": 1},
 *     "features": ["report", "sso"]
 *   }
 * }
 * }</pre>
 *
 * <p>{@code plan} 可省略（等同空套餐）。{@code expiresAt} 可以是 ISO-8601 时间或 epoch 毫秒，到期后
 * {@link TenantDescriptor#accessible()} 返回 {@code false}。{@code features} 是 {@code quotas} 的简写，列出的功能点
 * 记为配额 1；{@code @RequireTenantAccess("feature:report")} 的默认判定器按配额大于 0 放行。</p>
 *
 * <p>三种读取结果要区分：</p>
 * <ul>
 *     <li>没有记录或内容无法识别：{@link TenantStatus#UNKNOWN}，是否放行由 {@code chaos.tenant.fail-closed} 决定；</li>
 *     <li>租户 ID 格式非法：不访问 Redis，返回空租户的 {@code UNKNOWN}；</li>
 *     <li>Redis 读取失败：在 {@code staleIfErrorTtl} 内沿用最近一次已知值（故障期间不让全平台掉线）；没有可沿用的值时
 *     抛 {@link TenantStatusUnavailableException}，上层返回 503 而不是 403。读取失败不写缓存，恢复后立即生效。</li>
 * </ul>
 *
 * <p>失效通知：租户停用、套餐变更后，租户中心向失效频道发布租户 ID（{@link #publishInvalidation}），各实例通过
 * {@link #onMessage} 立即清掉本地缓存，不必等 {@code cacheTtl} 过期。发布 {@link #INVALIDATE_ALL} 清空全部。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class RedisTenantStatusProvider implements TenantStatusProvider, MessageListener {

    /**
     * 默认失效通知频道。
     */
    public static final String DEFAULT_INVALIDATION_CHANNEL = "chaos:tenant:status:invalidate";

    /**
     * 清空全部本地缓存的失效消息内容。
     */
    public static final String INVALIDATE_ALL = "*";

    /**
     * 默认的故障沿用时长。
     */
    public static final Duration DEFAULT_STALE_IF_ERROR_TTL = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(RedisTenantStatusProvider.class);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final StringRedisTemplate redisTemplate;

    private final String keyPrefix;

    private final Cache<String, TenantDescriptor> cache;

    /**
     * 最近一次成功读取的值，只在 Redis 读取失败时使用；为 {@code null} 表示不沿用。
     */
    private final Cache<String, TenantDescriptor> lastKnown;

    /**
     * 创建提供者，Redis 故障时沿用最近一次已知值 {@link #DEFAULT_STALE_IF_ERROR_TTL}。
     *
     * @param redisTemplate Redis 客户端
     * @param keyPrefix 租户状态的 key 前缀，后接租户 ID
     * @param cacheTtl 本地缓存时长，决定没有收到失效通知时租户停用后最多多久生效
     * @param cacheMaxSize 最多缓存的租户数
     */
    public RedisTenantStatusProvider(StringRedisTemplate redisTemplate, String keyPrefix, Duration cacheTtl,
            int cacheMaxSize) {
        this(redisTemplate, keyPrefix, cacheTtl, cacheMaxSize, DEFAULT_STALE_IF_ERROR_TTL);
    }

    /**
     * 创建提供者。
     *
     * @param redisTemplate Redis 客户端
     * @param keyPrefix 租户状态的 key 前缀，后接租户 ID
     * @param cacheTtl 本地缓存时长
     * @param cacheMaxSize 最多缓存的租户数
     * @param staleIfErrorTtl Redis 读取失败时沿用最近一次已知值的最长时间；为 {@code null}、零或负数时不沿用
     */
    public RedisTenantStatusProvider(StringRedisTemplate redisTemplate, String keyPrefix, Duration cacheTtl,
            int cacheMaxSize, Duration staleIfErrorTtl) {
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
        boolean stale = staleIfErrorTtl != null && !staleIfErrorTtl.isNegative() && !staleIfErrorTtl.isZero();
        this.lastKnown = stale
                ? Caffeine.newBuilder().expireAfterWrite(staleIfErrorTtl).maximumSize(cacheMaxSize).build()
                : null;
    }

    @Override
    public TenantDescriptor get(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return TenantDescriptor.unknown("");
        }
        String id = tenantId.trim();
        if (!ContextIdentifiers.isValidIdentifier(id)) {
            // 非法格式不拼进 Redis key，也不能交给 TenantDescriptor 构造（会抛 IllegalArgumentException）。
            return TenantDescriptor.unknown("");
        }
        try {
            // 加载抛出异常时 Caffeine 不写入缓存；同一租户的并发未命中只读一次 Redis
            return cache.get(id, this::load);
        } catch (RuntimeException ex) {
            TenantDescriptor stale = lastKnown == null ? null : lastKnown.getIfPresent(id);
            if (stale != null) {
                log.warn("Reading tenant descriptor failed, serving last known status {} of tenant {}: {}",
                        stale.status(), id, ex.toString());
                return stale;
            }
            log.warn("Reading tenant descriptor failed and no last known status of tenant {} is available: {}",
                    id, ex.toString());
            throw new TenantStatusUnavailableException("tenant status store is unavailable", ex);
        }
    }

    /**
     * 清除指定租户的本地缓存（含故障沿用值），下次访问重新读取 Redis。
     *
     * @param tenantId 租户 ID
     */
    public void invalidate(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return;
        }
        String id = tenantId.trim();
        cache.invalidate(id);
        if (lastKnown != null) {
            // 一并清掉沿用值：租户刚被停用时若 Redis 随后故障，不能再按旧的 ACTIVE 放行。
            lastKnown.invalidate(id);
        }
    }

    /**
     * 清空全部本地缓存（含故障沿用值）。
     */
    public void invalidateAll() {
        cache.invalidateAll();
        if (lastKnown != null) {
            lastKnown.invalidateAll();
        }
    }

    /**
     * 处理失效通知：消息内容是租户 ID，或 {@link #INVALIDATE_ALL}。
     */
    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        String payload = new String(message.getBody(), StandardCharsets.UTF_8).trim();
        if (payload.isEmpty()) {
            return;
        }
        if (INVALIDATE_ALL.equals(payload)) {
            invalidateAll();
        } else {
            invalidate(payload);
        }
    }

    /**
     * 向失效频道发布通知，供租户中心在写入新状态之后调用。
     *
     * <p>先写 Redis 中的租户状态，再发布通知；顺序反了，实例可能在新值写入前重新读到旧值并再缓存一个周期。</p>
     *
     * @param redisTemplate Redis 客户端
     * @param channel 失效频道，须与读取方 {@code chaos.tenant.redis-status.invalidation-channel} 一致
     * @param tenantId 租户 ID，或 {@link #INVALIDATE_ALL}
     */
    public static void publishInvalidation(StringRedisTemplate redisTemplate, String channel, String tenantId) {
        Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        if (channel == null || channel.isBlank() || tenantId == null || tenantId.isBlank()) {
            return;
        }
        redisTemplate.convertAndSend(channel, tenantId.trim());
    }

    private TenantDescriptor load(String tenantId) {
        TenantDescriptor descriptor = parse(tenantId, redisTemplate.opsForValue().get(keyPrefix + tenantId));
        if (lastKnown != null) {
            lastKnown.put(tenantId, descriptor);
        }
        return descriptor;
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
                plan(tenantId, node.path("plan")),
                enumValue(TenantIsolationMode.class, node.path("isolationMode"), TenantIsolationMode.SHARED_SCHEMA));
    }

    private static TenantPlan plan(String tenantId, JsonNode node) {
        if (!node.isObject()) {
            return TenantPlan.empty();
        }
        Map<String, Long> quotas = new LinkedHashMap<>();
        JsonNode features = node.path("features");
        if (features.isArray()) {
            for (JsonNode feature : features) {
                if (feature.isString() && !feature.stringValue().isBlank()) {
                    quotas.put(feature.stringValue().trim(), 1L);
                }
            }
        }
        JsonNode quotaNode = node.path("quotas");
        if (quotaNode.isObject()) {
            // 显式配额优先于 features 简写：{"features":["export"],"quotas":{"export":0}} 表示关闭。
            for (Map.Entry<String, JsonNode> entry : quotaNode.properties()) {
                if (entry.getValue().isNumber() && !entry.getKey().isBlank()) {
                    quotas.put(entry.getKey().trim(), entry.getValue().longValue());
                }
            }
        }
        return new TenantPlan(text(node.path("code")), text(node.path("name")),
                expiresAt(tenantId, node.path("expiresAt")), quotas);
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.stringValue() : "";
    }

    private static Instant expiresAt(String tenantId, JsonNode node) {
        if (node.isNumber()) {
            return Instant.ofEpochMilli(node.longValue());
        }
        if (node.isString() && !node.stringValue().isBlank()) {
            try {
                return Instant.parse(node.stringValue().trim());
            } catch (DateTimeParseException ex) {
                // 无法识别的到期时间按“已到期”处理：宁可拒绝，也不把写错的到期时间当成永不过期。
                log.error("Plan expiresAt of tenant {} is not ISO-8601 nor epoch millis, treating the plan as expired",
                        tenantId);
                return Instant.EPOCH;
            }
        }
        return null;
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
