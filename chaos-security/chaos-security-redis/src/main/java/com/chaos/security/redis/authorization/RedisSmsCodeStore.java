package com.chaos.security.redis.authorization;

import com.chaos.authorization.sms.SmsCodeStore;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 基于 Redis 的多实例短信验证码存储与冷却防刷实现（使用单键 Lua 保证比对、失败次数累计作废与一次性删除原子执行）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisSmsCodeStore implements SmsCodeStore {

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
     * 创建 Redis 短信验证码存储（默认最多允许 5 次核验失败后自动作废）。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀
     */
    public RedisSmsCodeStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this(redisTemplate, keyPrefix, DEFAULT_MAX_VERIFY_ATTEMPTS);
    }

    /**
     * 创建支持自定义最大核验失败次数的 Redis 短信验证码存储。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀
     * @param maxVerifyAttempts 最大核验失败次数（至少为 1）
     */
    public RedisSmsCodeStore(StringRedisTemplate redisTemplate, String keyPrefix, int maxVerifyAttempts) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.prefix = RedisKeyPrefixes.normalize(keyPrefix, "chaos:authorization:sms-code");
        this.maxVerifyAttempts = Math.max(1, maxVerifyAttempts);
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
    public void releaseSendCooldown(String tenant, String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return;
        }
        redisTemplate.delete(cooldownKey(tenant, mobile));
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
        Long result = redisTemplate.execute(
                CONSUME_SCRIPT,
                List.of(codeKey(tenant, mobile)),
                codeDigest,
                String.valueOf(maxVerifyAttempts));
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
