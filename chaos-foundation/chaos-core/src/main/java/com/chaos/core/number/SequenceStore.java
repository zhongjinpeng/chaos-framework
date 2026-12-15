package com.chaos.core.number;

import com.chaos.core.annotation.Beta;
import java.time.Duration;

/**
 * 计数器存储：按 key 原子递增。
 *
 * <p>实现：{@link InMemorySequenceStore}（仅开发）、chaos-redis 的 {@code RedisSequenceStore}、
 * chaos-service 的 {@code JdbcSequenceStore}（号段分配）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface SequenceStore {

    /**
     * 返回 key 的下一个值（从 1 开始）。
     *
     * @param key 计数器 key
     * @param ttl 计数器的保留时长（周期结束后可以清理）；{@code null} 表示永久
     * @return 下一个值
     */
    long next(String key, Duration ttl);
}
