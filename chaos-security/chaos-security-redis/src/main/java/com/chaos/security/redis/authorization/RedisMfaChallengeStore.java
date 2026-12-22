package com.chaos.security.redis.authorization;

import com.chaos.authorization.mfa.MfaChallenge;
import com.chaos.authorization.mfa.MfaChallengeStore;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import tools.jackson.databind.json.JsonMapper;

/**
 * 两步验证状态的 Redis 存储。
 *
 * @author Michael
 * @since 4.4.0
 */
public class RedisMfaChallengeStore implements MfaChallengeStore {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static final DefaultRedisScript<Long> SAVE_SCRIPT = new DefaultRedisScript<>("""
            redis.call('HSET', KEYS[1], 'data', ARGV[1], 'attempts', '0')
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<String> ATTEMPT_SCRIPT = new DefaultRedisScript<>("""
            local data = redis.call('HGET', KEYS[1], 'data')
            if not data then return nil end
            if redis.call('HINCRBY', KEYS[1], 'attempts', 1) > tonumber(ARGV[1]) then return nil end
            return data
            """, String.class);

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;

    public RedisMfaChallengeStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate");
        this.keyPrefix = RedisKeyPrefixes.normalize(keyPrefix, "chaos:authorization:mfa") + ':';
    }

    @Override
    public void save(MfaChallenge challenge, Duration ttl) {
        redisTemplate.execute(SAVE_SCRIPT, List.of(challengeKey(challenge.id())),
                MAPPER.writeValueAsString(challenge), Long.toString(ttl.toMillis()));
    }

    @Override
    public Optional<MfaChallenge> attempt(String id, int maxAttempts) {
        String data = redisTemplate.execute(ATTEMPT_SCRIPT, List.of(challengeKey(id)), Integer.toString(maxAttempts));
        return Optional.ofNullable(data).map(json -> MAPPER.readValue(json, MfaChallenge.class));
    }

    @Override
    public boolean remove(String id) {
        return Boolean.TRUE.equals(redisTemplate.delete(challengeKey(id)));
    }

    @Override
    public boolean claimOnce(String key, Duration ttl) {
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(keyPrefix + "used:" + key, "1", ttl));
    }

    private String challengeKey(String id) {
        return keyPrefix + "challenge:" + id;
    }
}
