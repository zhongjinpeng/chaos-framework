package com.chaos.web.reactive.idempotent;

import com.chaos.core.idempotent.IdempotentAcquisition;
import com.chaos.core.idempotent.IdempotentRepository;
import java.time.Duration;
import java.util.Objects;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * 将框架标准 {@link IdempotentRepository}（如 {@code chaos-redis-starter} 提供的 Redisson 幂等仓储）适配为
 * {@link ReactiveIdempotentRepository} 的弹性调度桥接器。
 *
 * <p>默认在 {@link Schedulers#boundedElastic()} 上执行底层阻塞调用，避免阻塞 Netty 事件循环线程，
 * 使 WebFlux 服务仅引入 {@code chaos-redis-starter} 即可在生产模式下获得分布式幂等防重能力。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class IdempotentRepositoryReactiveAdapter implements ReactiveIdempotentRepository {

    private final IdempotentRepository delegate;

    private final Scheduler scheduler;

    /**
     * 创建默认运行在 {@link Schedulers#boundedElastic()} 调度器上的响应式幂等仓储桥接器。
     *
     * @param delegate 标准幂等仓储
     */
    public IdempotentRepositoryReactiveAdapter(IdempotentRepository delegate) {
        this(delegate, Schedulers.boundedElastic());
    }

    /**
     * 创建指定调度器的响应式幂等仓储桥接器。
     *
     * @param delegate 标准幂等仓储
     * @param scheduler 执行存储操作的调度器
     */
    public IdempotentRepositoryReactiveAdapter(IdempotentRepository delegate, Scheduler scheduler) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
    }

    @Override
    public Mono<Boolean> saveIfAbsent(String key, Duration ttl) {
        return Mono.fromCallable(() -> delegate.saveIfAbsent(key, ttl))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<Void> remove(String key) {
        return Mono.<Void>fromRunnable(() -> delegate.remove(key))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<String> acquire(String key, Duration ttl) {
        return Mono.fromCallable(() -> delegate.acquire(key, ttl).orElse(null))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<Void> release(String key, String ownerToken) {
        return Mono.<Void>fromRunnable(() -> delegate.release(key, ownerToken))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<IdempotentAcquisition> acquire(String key, Duration ttl, String fingerprint) {
        return Mono.fromCallable(() -> delegate.acquire(key, ttl, fingerprint))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<Boolean> exists(String key) {
        return Mono.fromCallable(() -> delegate.exists(key))
                .subscribeOn(scheduler);
    }

    @Override
    public Mono<Void> save(String key, Duration ttl) {
        return Mono.<Void>fromRunnable(() -> delegate.save(key, ttl))
                .subscribeOn(scheduler);
    }

    /**
     * 返回被适配的底层幂等仓储实例。
     *
     * @return 底层幂等仓储
     */
    public IdempotentRepository delegate() {
        return delegate;
    }
}
