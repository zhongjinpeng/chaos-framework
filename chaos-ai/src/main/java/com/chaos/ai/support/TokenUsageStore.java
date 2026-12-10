package com.chaos.ai.support;

import java.time.Duration;

/**
 * token 用量计数存储，{@link TokenQuota} 使用。多实例部署必须使用共享存储（例如 {@code com.chaos.ai.redis.RedisTokenUsageStore}），
 * {@link InMemoryTokenUsageStore} 只适用于单实例开发环境。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface TokenUsageStore {

    /**
     * 当前累计值，不存在时为 0。
     */
    long get(String key);

    /**
     * 累加并返回累加后的值。
     *
     * @param key    计数 key
     * @param tokens 增量
     * @param ttl    key 的存活时间，到期后自动清除
     */
    long add(String key, long tokens, Duration ttl);
}
