package com.chaos.security.redis.authorization;

import com.chaos.authorization.code.VerificationCodeStore;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的多实例验证码存储与冷却防刷实现（使用单键 Lua 保证比对、失败次数累计作废与一次性删除原子执行）。
 *
 * <p>与渠道无关：短信与邮箱各用一个实例，通过不同的 key 前缀隔离。</p>
 *
 * @author Michael
 * @since 4.3.0
 */
public class RedisVerificationCodeStore implements VerificationCodeStore {

    /**
     * 单个验证码允许的最大核验失败次数，达到上限立即作废以阻断 6 位验证码在线穷举。
     */
    public static final int DEFAULT_MAX_VERIFY_ATTEMPTS = 5;

    private static final DefaultRedisScript<Long> CONSUME_SCRIPT = new DefaultRedisScript<>(
            "local raw = redis.call('GET', KEYS[1]); "
                    + "if not raw then return 0 end; "
                    + "local sep = string.find(raw, '\\n', 1, true); "
                    + "local stored = sep and string.sub(raw, 1, sep - 1) or raw; "
                    + "local fails = sep and (tonumber(string.sub(raw, sep + 1)) or 0) or 0; "
                    + "if stored == ARGV[1] then redis.call('DEL', KEYS[1]); return 1 end; "
                    + "fails = fails + 1; "
                    + "local maxAttempts = tonumber(ARGV[2]) or 5; "
                    + "if fails >= maxAttempts then "
                    + "  redis.call('DEL', KEYS[1]); "
                    + "else "
                    + "  local pttl = redis.call('PTTL', KEYS[1]); "
                    + "  if pttl > 0 then redis.call('SET', KEYS[1], stored .. '\\n' .. fails, 'PX', pttl) "
                    + "  else redis.call('DEL', KEYS[1]) end; "
                    + "end; "
                    + "return 0",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    private final String prefix;

    private final int maxVerifyAttempts;

    /**
     * 创建 Redis 验证码存储。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀，为空时使用 {@code defaultKeyPrefix}
     * @param defaultKeyPrefix 默认 key 前缀
     * @param maxVerifyAttempts 最大核验失败次数（至少为 1）
     */
    public RedisVerificationCodeStore(
            StringRedisTemplate redisTemplate, String keyPrefix, String defaultKeyPrefix, int maxVerifyAttempts) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.prefix = RedisKeyPrefixes.normalize(keyPrefix, defaultKeyPrefix);
        this.maxVerifyAttempts = Math.max(1, maxVerifyAttempts);
    }

    @Override
    public boolean tryAcquireSendCooldown(String tenant, String target, Duration cooldown) {
        if (cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(cooldownKey(tenant, target), "1", cooldown);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public void releaseSendCooldown(String tenant, String target) {
        if (target == null || target.isBlank()) {
            return;
        }
        redisTemplate.delete(cooldownKey(tenant, target));
    }

    @Override
    public void save(String tenant, String target, String codeDigest, Duration ttl) {
        if (target == null || target.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return;
        }
        Duration effectiveTtl = (ttl == null || ttl.isZero() || ttl.isNegative())
                ? Duration.ofMinutes(5)
                : ttl;
        redisTemplate.opsForValue().set(codeKey(tenant, target), codeDigest, effectiveTtl);
    }

    @Override
    public boolean consume(String tenant, String target, String codeDigest) {
        if (target == null || target.isBlank() || codeDigest == null || codeDigest.isBlank()) {
            return false;
        }
        Long result = redisTemplate.execute(
                CONSUME_SCRIPT,
                List.of(codeKey(tenant, target)),
                codeDigest,
                String.valueOf(maxVerifyAttempts));
        return result != null && result == 1L;
    }

    private String codeKey(String tenant, String target) {
        return prefix + ":code:" + normalizeTenant(tenant) + ":" + target.trim();
    }

    private String cooldownKey(String tenant, String target) {
        return prefix + ":cooldown:" + normalizeTenant(tenant) + ":" + target.trim();
    }

    private static String normalizeTenant(String tenant) {
        return (tenant == null || tenant.isBlank()) ? "default" : tenant.trim();
    }
}
