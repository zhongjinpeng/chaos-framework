package com.chaos.security.redis.authorization;

import com.chaos.authorization.token.RefreshTokenTombstone;
import com.chaos.authorization.token.RefreshTokenTombstoneStore;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的跨节点共享 refresh token 重放墓碑存储（使用 Lua 保证读取与删除原子性）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisRefreshTokenTombstoneStore implements RefreshTokenTombstoneStore {

    private static final DefaultRedisScript<String> CONSUME_SCRIPT = new DefaultRedisScript<>(
            "local value = redis.call('GET', KEYS[1]); "
                    + "if not value then return nil end; "
                    + "redis.call('DEL', KEYS[1]); "
                    + "return value",
            String.class
    );

    private final StringRedisTemplate redisTemplate;

    private final String prefix;

    /**
     * 创建 Redis 重放墓碑存储。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀
     */
    public RedisRefreshTokenTombstoneStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.prefix = RedisKeyPrefixes.normalize(keyPrefix, "chaos:authorization:refresh-tombstone");
    }

    @Override
    public void put(String tokenHash, RefreshTokenTombstone tombstone, Duration ttl) {
        if (tokenHash == null || tokenHash.isBlank() || tombstone == null) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero())
                ? Duration.ofDays(30)
                : ttl;
        redisTemplate.opsForValue().set(key(tokenHash), encode(tombstone), effectiveTtl);
    }

    @Override
    public RefreshTokenTombstone consume(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        String raw = redisTemplate.execute(CONSUME_SCRIPT, List.of(key(tokenHash)));
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return decode(raw);
    }

    /**
     * 用 {@code SET NX PX} 占用刷新名额，多实例共享。
     */
    @Override
    public boolean tryClaim(String tokenHash, Duration ttl) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return true;
        }
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero()) ? Duration.ofMinutes(1) : ttl;
        return Boolean.TRUE.equals(redisTemplate.opsForValue()
                .setIfAbsent(prefix + ":claim:" + tokenHash.trim(), "1", effectiveTtl));
    }

    @Override
    public void releaseClaim(String tokenHash) {
        if (tokenHash != null && !tokenHash.isBlank()) {
            redisTemplate.delete(prefix + ":claim:" + tokenHash.trim());
        }
    }

    private String key(String tokenHash) {
        return prefix + ":" + tokenHash.trim();
    }

    static String encode(RefreshTokenTombstone tombstone) {
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(tombstone.authorizationId().getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(tombstone.tenantId().getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(tombstone.principalName().getBytes(StandardCharsets.UTF_8)) + "."
                + encoder.encodeToString(tombstone.clientId().getBytes(StandardCharsets.UTF_8));
    }

    static RefreshTokenTombstone decode(String encoded) {
        String[] parts = encoded.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        Base64.Decoder decoder = Base64.getUrlDecoder();
        try {
            return new RefreshTokenTombstone(
                    new String(decoder.decode(parts[0]), StandardCharsets.UTF_8),
                    new String(decoder.decode(parts[1]), StandardCharsets.UTF_8),
                    new String(decoder.decode(parts[2]), StandardCharsets.UTF_8),
                    new String(decoder.decode(parts[3]), StandardCharsets.UTF_8)
            );
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
