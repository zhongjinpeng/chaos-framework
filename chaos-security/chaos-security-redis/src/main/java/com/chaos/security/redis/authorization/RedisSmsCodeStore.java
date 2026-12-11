package com.chaos.security.redis.authorization;

import com.chaos.authorization.sms.SmsCodeStore;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis 的多实例短信验证码存储与冷却防刷实现（使用单键 Lua 保证比对、失败次数累计作废与一次性删除原子执行）。
 *
 * <p>存储逻辑由 {@link RedisVerificationCodeStore} 提供，本类只把它标记为短信渠道的存储。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisSmsCodeStore extends RedisVerificationCodeStore implements SmsCodeStore {

    /**
     * 单个验证码允许的最大核验失败次数，达到上限立即作废以阻断 6 位验证码在线穷举。
     */
    public static final int DEFAULT_MAX_VERIFY_ATTEMPTS = 5;

    private static final String DEFAULT_KEY_PREFIX = "chaos:authorization:sms-code";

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
        super(redisTemplate, keyPrefix, DEFAULT_KEY_PREFIX, maxVerifyAttempts);
    }
}
