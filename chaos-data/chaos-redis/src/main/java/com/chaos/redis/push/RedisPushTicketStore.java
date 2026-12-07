package com.chaos.redis.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.push.PushTicket;
import com.chaos.core.push.PushTicketStore;
import com.chaos.redis.key.RedisKeyPrefix;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 基于 Redis 与原子 Lua 脚本的多实例 SSE 一次性短期连接票据存储。
 *
 * <p>签发时为票据写入受限于短 TTL 的 Redis 键值；消费时通过单条 Lua 脚本原子执行 {@code GET + DEL}，
 * 确保集群多副本并发请求同一票据时有且仅有一次能够成功建立连接，彻底消除重放窗口。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class RedisPushTicketStore implements PushTicketStore {

    private static final String KEY_NAMESPACE = "chaos:push:ticket:";

    private static final String FORMAT_VERSION = "v1";

    private static final int MAX_TICKET_LENGTH = 128;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    static final RedisScript<String> CONSUME_AND_DELETE_SCRIPT = new DefaultRedisScript<>(
            "local payload = redis.call('GET', KEYS[1])\n"
                    + "if payload then\n"
                    + "    redis.call('DEL', KEYS[1])\n"
                    + "end\n"
                    + "return payload",
            String.class);

    private final StringRedisTemplate redisTemplate;

    private final RedisKeyPrefix keyPrefix;

    private final Clock clock;

    /**
     * 使用系统 UTC 时钟创建 Redis 一次性连接票据存储。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix 应用级 Redis key 前缀
     */
    public RedisPushTicketStore(StringRedisTemplate redisTemplate, RedisKeyPrefix keyPrefix) {
        this(redisTemplate, keyPrefix, Clock.systemUTC());
    }

    /**
     * 使用指定时钟创建 Redis 一次性连接票据存储。
     *
     * @param redisTemplate 字符串 Redis 模板
     * @param keyPrefix 应用级 Redis key 前缀
     * @param clock 时钟
     */
    public RedisPushTicketStore(StringRedisTemplate redisTemplate, RedisKeyPrefix keyPrefix, Clock clock) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public PushTicket issue(String tenantId, String userId, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl must not be null");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        byte[] randomBytes = new byte[24];
        RANDOM.nextBytes(randomBytes);
        String ticketId = URL_ENCODER.encodeToString(randomBytes);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        PushTicket issued = new PushTicket(ticketId, tenantId, userId, expiresAt);
        long ttlMillis = Math.max(1L, ttl.toMillis());
        redisTemplate.opsForValue().set(redisKey(ticketId), encodePayload(issued), Duration.ofMillis(ttlMillis));
        return issued;
    }

    @Override
    public Optional<PushTicket> consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        String trimmed = ticket.trim();
        if (trimmed.length() > MAX_TICKET_LENGTH) {
            return Optional.empty();
        }
        String payload = redisTemplate.execute(CONSUME_AND_DELETE_SCRIPT, List.of(redisKey(trimmed)));
        if (payload == null || payload.isBlank()) {
            return Optional.empty();
        }
        Optional<PushTicket> decoded = decodePayload(trimmed, payload);
        if (decoded.isEmpty() || decoded.get().isExpired(clock.instant())) {
            return Optional.empty();
        }
        return decoded;
    }

    private String redisKey(String ticketId) {
        return keyPrefix.apply(KEY_NAMESPACE + ticketId);
    }

    private static String encodePayload(PushTicket ticket) {
        String encodedTenant = URL_ENCODER.encodeToString(ticket.tenantId().getBytes(StandardCharsets.UTF_8));
        String encodedUser = URL_ENCODER.encodeToString(ticket.userId().getBytes(StandardCharsets.UTF_8));
        return FORMAT_VERSION + "|" + encodedTenant + "|" + encodedUser + "|" + ticket.expiresAt().toEpochMilli();
    }

    private static Optional<PushTicket> decodePayload(String ticketId, String payload) {
        String[] parts = payload.split("\\|", -1);
        if (parts.length != 4 || !FORMAT_VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        try {
            String tenantId = new String(URL_DECODER.decode(parts[1]), StandardCharsets.UTF_8);
            String userId = new String(URL_DECODER.decode(parts[2]), StandardCharsets.UTF_8);
            long epochMilli = Long.parseLong(parts[3]);
            return Optional.of(new PushTicket(ticketId, tenantId, userId, Instant.ofEpochMilli(epochMilli)));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
