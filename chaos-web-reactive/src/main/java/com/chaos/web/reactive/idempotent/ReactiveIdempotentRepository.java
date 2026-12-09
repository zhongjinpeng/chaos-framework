package com.chaos.web.reactive.idempotent;

import com.chaos.core.idempotent.IdempotentAcquisition;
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

    /**
     * 原子占位并把载荷指纹记录在占位上，语义与
     * {@code IdempotentRepository#acquire(String, Duration, String)} 一致：占位已被持有时在同一次原子操作中比较指纹。
     *
     * <p>默认实现委托 {@link #acquire(String, Duration)}，占用时发出 {@link IdempotentAcquisition#unverified()}，
     * 由调用方回退到非原子的指纹标记校验。</p>
     *
     * @param key 幂等键
     * @param ttl 过期时长
     * @param fingerprint 载荷指纹
     * @return 占位结果
     */
    default Mono<IdempotentAcquisition> acquire(String key, Duration ttl, String fingerprint) {
        return acquire(key, ttl)
                .map(IdempotentAcquisition::acquired)
                .defaultIfEmpty(IdempotentAcquisition.unverified());
    }

    /**
     * 判断幂等键当前是否存在且未过期（用于载荷指纹标记校验）。
     *
     * <p>默认实现以"探测占位后立即释放"模拟，实现方应覆盖为只读查询。</p>
     *
     * @param key 幂等键
     * @return 存在时发出 {@code true}
     */
    default Mono<Boolean> exists(String key) {
        return acquire(key, Duration.ofSeconds(5))
                .flatMap(token -> release(key, token).thenReturn(Boolean.FALSE))
                .defaultIfEmpty(Boolean.TRUE);
    }

    /**
     * 无条件写入或覆盖幂等标记（用于载荷指纹标记）；默认实现先删除再占位。
     *
     * @param key 幂等键
     * @param ttl 过期时长
     * @return 写入完成信号
     */
    default Mono<Void> save(String key, Duration ttl) {
        return remove(key).then(saveIfAbsent(key, ttl)).then();
    }
}
