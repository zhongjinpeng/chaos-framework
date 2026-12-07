package com.chaos.security.redis.signature;

import com.chaos.security.api.signature.NonceStore;
import java.time.Duration;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis {@code SET NX PX} 的 nonce 存储，多实例共享，防止请求被转发到其他实例后重放。
 *
 * <p>网关与资源服务器可能各自校验同一请求，key 前缀按调用方隔离，不按应用隔离：同一 nonce 在整个系统内只能使用一次。
 * 如果网关和下游服务都开启了签名校验，下游会把网关已校验过的请求判为重放，因此同一路径只在一处开启。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisNonceStore implements NonceStore {

    /**
     * key 前缀。
     */
    public static final String KEY_PREFIX = "chaos:security:api-signature:nonce:";

    private final StringRedisTemplate redisTemplate;

    /**
     * 创建 Redis nonce 存储。
     *
     * @param redisTemplate 字符串 Redis 模板
     */
    public RedisNonceStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
    }

    @Override
    public boolean markIfAbsent(String appKey, String nonce, Duration ttl) {
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + appKey + ":" + nonce, "1", ttl));
    }
}
