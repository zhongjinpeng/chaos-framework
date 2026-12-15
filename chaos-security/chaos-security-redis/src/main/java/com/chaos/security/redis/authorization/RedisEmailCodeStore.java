package com.chaos.security.redis.authorization;

import com.chaos.authorization.email.EmailCodeStore;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis 的多实例邮箱验证码存储，规则与 {@link RedisSmsCodeStore} 相同：只存摘要、一次性消费，
 * 同一验证码核验失败达到上限后立即作废。
 *
 * @author Michael
 * @since 4.3.0
 */
public class RedisEmailCodeStore extends RedisVerificationCodeStore implements EmailCodeStore {

    /**
     * 单个验证码允许的最大核验失败次数。
     */
    public static final int DEFAULT_MAX_VERIFY_ATTEMPTS = 5;

    private static final String DEFAULT_KEY_PREFIX = "chaos:authorization:email-code";

    /**
     * 创建 Redis 邮箱验证码存储（最多允许 5 次核验失败后自动作废）。
     *
     * @param redisTemplate Redis 字符串模板
     * @param keyPrefix key 前缀
     */
    public RedisEmailCodeStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        super(redisTemplate, keyPrefix, DEFAULT_KEY_PREFIX, DEFAULT_MAX_VERIFY_ATTEMPTS);
    }
}
