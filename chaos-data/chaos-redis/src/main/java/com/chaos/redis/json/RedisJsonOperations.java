package com.chaos.redis.json;

import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 以 JSON 字符串存取对象的 Redis 键值操作，基于 {@link StringRedisTemplate} 与应用统一的 Jackson {@link ObjectMapper}。
 *
 * <p>只解决"对象 ↔ JSON ↔ Redis 字符串"这一段重复代码，不是 {@code StringRedisTemplate} 的全量封装：
 * Hash、List、计数、锁、限流等请直接使用 {@code StringRedisTemplate} 或框架对应组件
 * （{@code CacheAsideTemplate}、{@code DistributedLock}、{@code RateLimiter}、{@code RedisBatchOperations}）。</p>
 *
 * <p><b>key 前缀与租户段：</b>容器中的默认 Bean 默认<b>不加</b> {@code chaos.redis.key-prefix}，也不带租户段，key 原样写入
 * （升级不会让已有 key 失效）；新服务建议设置 {@code chaos.redis.json.key-prefix-enabled=true} 与
 * {@code chaos.redis.json.tenant-scoped=true}，让默认 Bean 带上应用前缀并按租户隔离。
 * 跨服务约定的 key（例如网关读取的租户状态、访问策略）必须原样使用；只在本服务内部使用的 key，
 * 用 {@link #withKeyPrefix(RedisKeyPrefix)} 得到加前缀的视图，避免多个服务共用 Redis 时冲突。</p>
 *
 * <p><b>读失败不抛出：</b>值不是合法 JSON 或与目标类型不匹配（例如类结构变化后读到旧数据）时，
 * 记录 WARN 日志（只含 key 与目标类型，不含值）并按不存在处理，调用方可以回源重建。写入时序列化失败属于编程错误，直接抛出。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class RedisJsonOperations {

    private static final Logger log = LoggerFactory.getLogger(RedisJsonOperations.class);

    private final StringRedisTemplate redisTemplate;

    private final ObjectMapper objectMapper;

    private final RedisKeyPrefix keyPrefix;

    private final boolean tenantScoped;

    /**
     * 创建不加 key 前缀的 JSON 操作。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param objectMapper JSON 序列化器，建议使用容器中的 {@code JsonMapper}
     */
    public RedisJsonOperations(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, RedisKeyPrefix.none());
    }

    private RedisJsonOperations(StringRedisTemplate redisTemplate, ObjectMapper objectMapper, RedisKeyPrefix keyPrefix) {
        this(redisTemplate, objectMapper, keyPrefix, false);
    }

    private RedisJsonOperations(
            StringRedisTemplate redisTemplate, ObjectMapper objectMapper, RedisKeyPrefix keyPrefix, boolean tenantScoped) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix must not be null");
        this.tenantScoped = tenantScoped;
    }

    /**
     * 返回按当前租户隔离 key 的视图：key 前插入 {@code t:<租户 ID>:}，没有租户上下文时为 {@code global:}，
     * 与缓存 key（{@code TenantAwareCacheKeyStrategy}）的写法一致；key 前缀仍加在最外层。
     *
     * @return 带租户段的 JSON 操作
     * @since 4.4.0
     */
    public RedisJsonOperations withTenantScope() {
        return new RedisJsonOperations(redisTemplate, objectMapper, keyPrefix, true);
    }

    /**
     * 返回给每个 key 加上指定前缀的视图，与当前实例共用 Redis 模板与序列化器。
     *
     * @param prefix key 前缀，通常注入容器中的 {@link RedisKeyPrefix}（来自 {@code chaos.redis.key-prefix}）
     * @return 加前缀的 JSON 操作
     */
    public RedisJsonOperations withKeyPrefix(RedisKeyPrefix prefix) {
        return new RedisJsonOperations(
                redisTemplate, objectMapper, Objects.requireNonNull(prefix, "prefix must not be null"), tenantScoped);
    }

    /**
     * 写入不过期的值，覆盖已有值。
     *
     * @param key key
     * @param value 值，不能为 {@code null}（删除请用 {@link #delete(String)}）
     */
    public void set(String key, Object value) {
        redisTemplate.opsForValue().set(redisKey(key), write(value));
    }

    /**
     * 写入带过期时间的值，覆盖已有值。
     *
     * @param key key
     * @param value 值，不能为 {@code null}
     * @param ttl 过期时间，必须为正
     */
    public void set(String key, Object value, Duration ttl) {
        redisTemplate.opsForValue().set(redisKey(key), write(value), requirePositive(ttl));
    }

    /**
     * key 不存在时写入带过期时间的值（{@code SET NX PX}）。
     *
     * @param key key
     * @param value 值，不能为 {@code null}
     * @param ttl 过期时间，必须为正
     * @return 写入成功返回 {@code true}；key 已存在返回 {@code false}
     */
    public boolean setIfAbsent(String key, Object value, Duration ttl) {
        return Boolean.TRUE.equals(
                redisTemplate.opsForValue().setIfAbsent(redisKey(key), write(value), requirePositive(ttl)));
    }

    /**
     * 读取并反序列化为指定类型。
     *
     * @param key key
     * @param type 目标类型
     * @param <T> 目标类型
     * @return 值；key 不存在或值无法反序列化时为空
     */
    public <T> Optional<T> get(String key, Class<T> type) {
        Objects.requireNonNull(type, "type must not be null");
        String fullKey = redisKey(key);
        return Optional.ofNullable(read(fullKey, redisTemplate.opsForValue().get(fullKey), type.getName(),
                json -> objectMapper.readValue(json, type)));
    }

    /**
     * 读取并反序列化为泛型类型，例如 {@code new TypeReference<List<OrderDTO>>() {}}。
     *
     * @param key key
     * @param type 目标类型
     * @param <T> 目标类型
     * @return 值；key 不存在或值无法反序列化时为空
     */
    public <T> Optional<T> get(String key, TypeReference<T> type) {
        Objects.requireNonNull(type, "type must not be null");
        String fullKey = redisKey(key);
        return Optional.ofNullable(read(fullKey, redisTemplate.opsForValue().get(fullKey), type.getType().getTypeName(),
                json -> objectMapper.readValue(json, type)));
    }

    /**
     * 一次网络往返批量读取（{@code MGET}），结果按传入顺序排列。
     *
     * @param keys key 集合
     * @param type 目标类型
     * @param <T> 目标类型
     * @return 存在且可反序列化的 key → 值，key 为调用方传入的原始 key（不含前缀）
     */
    public <T> Map<String, T> multiGet(Collection<String> keys, Class<T> type) {
        Objects.requireNonNull(keys, "keys must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Map<String, T> result = new LinkedHashMap<>();
        if (keys.isEmpty()) {
            return result;
        }
        List<String> requested = new ArrayList<>(keys);
        List<String> fullKeys = requested.stream().map(this::redisKey).toList();
        List<String> values = redisTemplate.opsForValue().multiGet(fullKeys);
        if (values == null) {
            return result;
        }
        for (int i = 0; i < requested.size() && i < values.size(); i++) {
            T value = read(fullKeys.get(i), values.get(i), type.getName(), json -> objectMapper.readValue(json, type));
            if (value != null) {
                result.put(requested.get(i), value);
            }
        }
        return result;
    }

    /**
     * 删除 key。
     *
     * @param key key
     * @return key 存在并被删除时返回 {@code true}
     */
    public boolean delete(String key) {
        return Boolean.TRUE.equals(redisTemplate.delete(redisKey(key)));
    }

    /**
     * 实际写入 Redis 的完整 key（含前缀），便于日志与排查。
     *
     * @param key 调用方使用的 key
     * @return 完整 key
     */
    public String redisKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        if (!tenantScoped) {
            return keyPrefix.apply(key);
        }
        String tenantId = com.chaos.core.context.RequestContext.tenantId();
        String trimmed = tenantId == null ? "" : tenantId.trim();
        String scoped = trimmed.isEmpty()
                ? "global:" + key
                : "t:" + com.chaos.redis.key.TenantAwareCacheKeyStrategy.escapeTenantId(trimmed) + ":" + key;
        return keyPrefix.apply(scoped);
    }

    private String write(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("value must not be null; use delete(key) to remove a key");
        }
        return objectMapper.writeValueAsString(value);
    }

    private static <T> T read(String fullKey, String json, String typeName, JsonReader<T> reader) {
        if (json == null) {
            return null;
        }
        try {
            return reader.read(json);
        } catch (JacksonException ex) {
            log.warn("Ignoring Redis value that cannot be read as {}: key={}, error={}",
                    typeName, fullKey, ex.getOriginalMessage());
            return null;
        }
    }

    private static Duration requirePositive(Duration ttl) {
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        return ttl;
    }

    @FunctionalInterface
    private interface JsonReader<T> {

        T read(String json);
    }
}
