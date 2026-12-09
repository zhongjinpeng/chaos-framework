package com.chaos.security.redis.signature;

import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis 动态读取开放 API 调用方凭据的 {@link ApiCredentialProvider} 实现。
 *
 * <p>每个 {@code appKey} 对应一个独立字符串键（默认前缀 {@code chaos:security:api-signature:credential:}），
 * 值为 JSON 对象 {@code {"appKey":..., "secret":..., "tenantId":..., "permissions":[...], "enabled":true}}。
 * 支持在线开通、轮换密钥或即时停用开放 API 合作方而无需重启资源服务或网关。</p>
 *
 * <p>吊销优先于静态兜底：{@link #revoke(String)} / {@link #delete(String)} 写入墓碑值
 * {@code {"appKey":...,"revoked":true}}，查到墓碑时直接返回空，<b>不再</b>回落到静态配置源；
 * 只有 Redis 中完全没有该键时才查询静态兜底源。要让被吊销的静态 AppKey 恢复生效，
 * 须显式调用 {@link #purge(String)}（或直接删除该 Redis 键）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisApiCredentialProvider implements ApiCredentialProvider {

    /**
     * 默认 Redis 键前缀。
     */
    public static final String DEFAULT_KEY_PREFIX = "chaos:security:api-signature:credential:";

    private static final Logger log = LoggerFactory.getLogger(RedisApiCredentialProvider.class);

    private static final int MAX_APP_KEY_LENGTH = 64;

    private final StringRedisTemplate redisTemplate;

    private final String keyPrefix;

    private final ObjectMapper objectMapper;

    private final ApiCredentialProvider fallback;

    /**
     * 使用默认键前缀创建 Redis 凭据提供者。
     *
     * @param redisTemplate 字符串 Redis 模板
     */
    public RedisApiCredentialProvider(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY_PREFIX, new ObjectMapper(), null);
    }

    /**
     * 创建指定键前缀与序列化器的 Redis 凭据提供者。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix Redis 键前缀，空白时使用 {@link #DEFAULT_KEY_PREFIX}
     * @param objectMapper JSON 序列化器，为空时使用默认实例
     */
    public RedisApiCredentialProvider(
            StringRedisTemplate redisTemplate,
            String keyPrefix,
            ObjectMapper objectMapper) {
        this(redisTemplate, keyPrefix, objectMapper, null);
    }

    /**
     * 创建支持静态兜底源的 Redis 凭据提供者。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix Redis 键前缀，空白时使用 {@link #DEFAULT_KEY_PREFIX}
     * @param objectMapper JSON 序列化器，为空时使用默认实例
     * @param fallback Redis 未命中时的静态配置兜底源，可为 {@code null}
     */
    public RedisApiCredentialProvider(
            StringRedisTemplate redisTemplate,
            String keyPrefix,
            ObjectMapper objectMapper,
            ApiCredentialProvider fallback) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix == null || keyPrefix.isBlank() ? DEFAULT_KEY_PREFIX : keyPrefix.trim();
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.fallback = fallback;
    }

    @Override
    public Optional<ApiCredential> find(String appKey) {
        if (!isSafeAppKey(appKey)) {
            return Optional.empty();
        }
        String key = keyPrefix + appKey;
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return fallback == null ? Optional.empty() : fallback.find(appKey);
        }
        try {
            StoredCredential dto = objectMapper.readValue(json, StoredCredential.class);
            if (dto != null && Boolean.TRUE.equals(dto.revoked())) {
                return Optional.empty();
            }
            if (dto == null || dto.secret() == null) {
                return Optional.empty();
            }
            String resolvedAppKey = dto.appKey() == null || dto.appKey().isBlank() ? appKey : dto.appKey();
            if (!appKey.equals(resolvedAppKey)) {
                log.warn("Redis API 凭据中的 appKey 与查询键不一致，拒绝加载: key={}", key);
                return Optional.empty();
            }
            boolean enabled = dto.enabled() == null || dto.enabled();
            return Optional.of(new ApiCredential(
                    appKey,
                    dto.secret(),
                    dto.tenantId(),
                    dto.permissions() == null ? Set.of() : dto.permissions(),
                    enabled));
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            log.warn("解析 Redis 开放 API 凭据失败（key={}）：{}", key, ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 写入或更新单个开放 API 调用方凭据（供管理端或运维工具使用）。
     *
     * @param credential 调用方凭据
     */
    public void save(ApiCredential credential) {
        Objects.requireNonNull(credential, "credential must not be null");
        if (!isSafeAppKey(credential.appKey())) {
            throw new IllegalArgumentException("Illegal appKey: " + credential.appKey());
        }
        StoredCredential dto = new StoredCredential(
                credential.appKey(),
                credential.secret(),
                credential.tenantId(),
                new LinkedHashSet<>(credential.permissions()),
                credential.enabled(),
                null);
        try {
            redisTemplate.opsForValue().set(keyPrefix + credential.appKey(), objectMapper.writeValueAsString(dto));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化开放 API 凭据失败", ex);
        }
    }

    /**
     * 吊销指定 {@code appKey}：写入墓碑值，吊销同时压过静态配置兜底源中的同名凭据。
     *
     * @param appKey 调用方标识
     */
    public void revoke(String appKey) {
        if (!isSafeAppKey(appKey)) {
            throw new IllegalArgumentException("Illegal appKey: " + appKey);
        }
        StoredCredential tombstone = new StoredCredential(appKey, null, null, null, false, true);
        try {
            redisTemplate.opsForValue().set(keyPrefix + appKey, objectMapper.writeValueAsString(tombstone));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("序列化开放 API 凭据墓碑失败", ex);
        }
    }

    /**
     * 删除指定 {@code appKey} 的凭据。
     *
     * <p>等价于 {@link #revoke(String)}：写入墓碑而非物理删除键，避免同名静态兜底凭据被"复活"。
     * 需要物理删除并恢复静态兜底时使用 {@link #purge(String)}。</p>
     *
     * @param appKey 调用方标识
     */
    public void delete(String appKey) {
        if (isSafeAppKey(appKey)) {
            revoke(appKey);
        }
    }

    /**
     * 物理删除指定 {@code appKey} 的 Redis 键（含墓碑），此后查询回落到静态兜底源。
     *
     * @param appKey 调用方标识
     */
    public void purge(String appKey) {
        if (isSafeAppKey(appKey)) {
            redisTemplate.delete(keyPrefix + appKey);
        }
    }

    /**
     * 返回当前使用的 Redis 键前缀。
     */
    public String keyPrefix() {
        return keyPrefix;
    }

    private static boolean isSafeAppKey(String appKey) {
        if (appKey == null || appKey.isBlank() || appKey.length() > MAX_APP_KEY_LENGTH || !appKey.equals(appKey.strip())) {
            return false;
        }
        return appKey.chars().allMatch(c ->
                (c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                        || c == '-'
                        || c == '_'
                        || c == '.');
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record StoredCredential(
            String appKey,
            String secret,
            String tenantId,
            Set<String> permissions,
            Boolean enabled,
            Boolean revoked
    ) {
    }
}
