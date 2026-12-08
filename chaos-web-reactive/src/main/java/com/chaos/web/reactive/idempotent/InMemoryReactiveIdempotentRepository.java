package com.chaos.web.reactive.idempotent;

import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import java.time.Duration;
import reactor.core.publisher.Mono;

/**
 * 基于内存缓存的响应式幂等仓储默认实现（仅适用于单实例或开发测试）。
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryReactiveIdempotentRepository implements ReactiveIdempotentRepository {

    private final InMemoryIdempotentRepository delegate;

    /**
     * 创建内存响应式幂等仓储。
     */
    public InMemoryReactiveIdempotentRepository(int maxLocalKeys) {
        this.delegate = new InMemoryIdempotentRepository(maxLocalKeys);
    }

    @Override
    public Mono<Boolean> saveIfAbsent(String key, Duration ttl) {
        return Mono.fromSupplier(() -> delegate.saveIfAbsent(key, ttl));
    }

    @Override
    public Mono<Void> remove(String key) {
        return Mono.fromRunnable(() -> delegate.remove(key));
    }

    @Override
    public Mono<String> acquire(String key, Duration ttl) {
        return Mono.fromSupplier(() -> delegate.acquire(key, ttl).orElse(null));
    }

    @Override
    public Mono<Void> release(String key, String ownerToken) {
        return Mono.fromRunnable(() -> delegate.release(key, ownerToken));
    }
}
