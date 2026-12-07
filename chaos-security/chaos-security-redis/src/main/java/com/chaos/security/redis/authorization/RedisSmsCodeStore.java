package com.chaos.security.redis.authorization;

import com.chaos.authorization.sms.SmsCodeStore;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的多实例短信验证码存储与冷却防刷实现（使用 Lua 保证比对与一次性删除原子执行）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisSmsCodeStore implements SmsCodeStore {

    private static final DefaultRedisScript<Long> CONSUME_SCRIPT = new DefaultRedisScript<>(
            "local value = redis.call('GET', KEYS[1]); "
                    + "if not value then return 0 end; "
                    + "if value == ARGV[1] then redis.call('DEL', KEYS[1]); return 1 else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    private final String prefix;

    /**
     * 创建 Redis 短信验证码存储。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀
     */
    public RedisSmsCodeStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.prefix = RedisKeyPrefixes.normalize(keyPrefix, "chaos:authorization:sms-code");
    }

    @Override
    public boolean tryAcquireSendCooldown(String tenant, String mobile, Duration cooldown) {
        if (cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(cooldownKey(tenant, mobile), "1", cooldown);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public void save(String tenant, String mobile, String codeDigest, Duration ttl) {
        if (mobile == null || mobile.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isZero() || ttl.isNegative())
                ? Duration.ofMinutes(5)
                : ttl;
        redisTemplate.opsForValue().set(codeKey(tenant, mobile), codeDigest, effectiveTtl);
    }

    @Override
    public boolean consume(String tenant, String mobile, String codeDigest) {
        if (mobile == null || mobile.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return false;
        }
        Long result = redisTemplate.execute(CONSUME_SCRIPT, List.of(codeKey(tenant, mobile)), codeDigest);
        return result != null && result == 1L;
    }

    private String codeKey(String tenant, String mobile) {
        return prefix + ":code:" + normalizeTenant(tenant) + ":" + mobile.trim();
    }

    private String cooldownKey(String tenant, String mobile) {
        return prefix + ":cooldown:" + normalizeTenant(tenant) + ":" + mobile.trim();
    }

    private static String normalizeTenant(String tenant) {
        return (tenant == null || tenant.isBlank()) ? "default" : tenant.trim();
    }
}
