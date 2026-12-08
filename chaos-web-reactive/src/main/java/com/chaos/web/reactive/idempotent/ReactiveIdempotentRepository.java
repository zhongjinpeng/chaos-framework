package com.chaos.web.reactive.idempotent;

import java.time.Duration;
import reactor.core.publisher.Mono;

/**
 * 非阻塞响应式幂等防重仓储端口。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ReactiveIdempotentRepository {

    /**
     * 若幂等键尚未存在则原子写入并设置过期时间。
     *
     * @param key 幂等键
     * @param ttl 过期时长
     * @return {@code true} 表示首次占位成功；{@code false} 表示重复请求
     */
    Mono<Boolean> saveIfAbsent(String key, Duration ttl);

    /**
     * 释放指定幂等键（通常用于业务执行失败后允许重试）。
     */
    Mono<Void> remove(String key);

    /**
     * 原子占位并返回持有者令牌，语义与 {@code IdempotentRepository#acquire(String, Duration)} 一致。
     *
     * <p>默认回退到 {@link #saveIfAbsent(String, Duration)} 并返回空字符串令牌，以兼容不支持持有者校验的自定义实现。</p>
     *
     * @param key 幂等键
     * @param ttl 过期时长
     * @return 占位成功时发出持有者令牌；键已被占用时为空信号
     */
    default Mono<String> acquire(String key, Duration ttl) {
        return saveIfAbsent(key, ttl).filter(Boolean.TRUE::equals).map(saved -> "");
    }

    /**
     * 按持有者令牌原子比较并释放占位，防止超时后慢请求误删其他请求重新获取的占位；
     * 默认回退到 {@link #remove(String)}。
     *
     * @param key 幂等键
     * @param ownerToken {@link #acquire(String, Duration)} 发出的持有者令牌
     * @return 释放完成信号
     */
    default Mono<Void> release(String key, String ownerToken) {
        return remove(key);
    }
}
