package com.chaos.security.api.access;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 给动态策略来源加本地缓存与降级（装饰器）。
 *
 * <p>远端来源（数据库、Redis、配置中心）不能每次授权判定都查一次，因此在 TTL 内复用上一次结果。</p>
 *
 * <p>缓存到期后刷新失败立即传播异常，禁止延长旧快照寿命，以免遗漏新增 DENY 策略。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class CachingAuthorizationPolicySource implements AuthorizationPolicySource {

    private final AuthorizationPolicySource delegate;

    private final long ttlMillis;

    private final LongSupplier clock;

    private final Consumer<RuntimeException> failureHandler;

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();

    private final ReentrantLock refreshLock = new ReentrantLock();

    /**
     * 创建带缓存的策略来源。
     *
     * @param delegate 实际来源
     * @param ttl 缓存有效期，为 null 或非正数时不缓存
     */
    public CachingAuthorizationPolicySource(AuthorizationPolicySource delegate, Duration ttl) {
        this(delegate, ttl, System::currentTimeMillis, failure -> {
        });
    }

    /**
     * 创建带缓存的策略来源，并指定拉取失败的处理方式（通常是打日志）。
     */
    public CachingAuthorizationPolicySource(
            AuthorizationPolicySource delegate,
            Duration ttl,
            Consumer<RuntimeException> failureHandler) {
        this(delegate, ttl, System::currentTimeMillis, failureHandler);
    }

    /**
     * 创建带缓存的策略来源，并指定时钟（便于测试）。
     */
    public CachingAuthorizationPolicySource(
            AuthorizationPolicySource delegate,
            Duration ttl,
            LongSupplier clock,
            Consumer<RuntimeException> failureHandler) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.ttlMillis = ttl == null || ttl.isNegative() ? 0L : ttl.toMillis();
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.failureHandler = failureHandler == null ? failure -> {
        } : failureHandler;
    }

    @Override
    public List<AuthorizationPolicy> policies() {
        long now = clock.getAsLong();
        Snapshot current = snapshot.get();
        if (current != null && now < current.expiresAt()) {
            return current.policies();
        }
        // TTL 到期时单飞刷新，避免高并发瞬间击穿远端策略源；刷新失败仍 fail-closed 向上传播。
        refreshLock.lock();
        try {
            long checkNow = clock.getAsLong();
            Snapshot doubleChecked = snapshot.get();
            if (doubleChecked != null && checkNow < doubleChecked.expiresAt()) {
                return doubleChecked.policies();
            }
            List<AuthorizationPolicy> loaded = load();
            snapshot.set(new Snapshot(loaded, checkNow + ttlMillis));
            return loaded;
        } catch (RuntimeException ex) {
            failureHandler.accept(ex);
            throw ex;
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * 丢弃缓存，下次取策略时重新拉取。
     */
    public void refresh() {
        snapshot.set(null);
    }

    /**
     * 当前缓存中的策略数量；尚未拉取过时返回 0。
     */
    public int cachedSize() {
        Snapshot current = snapshot.get();
        return current == null ? 0 : current.policies().size();
    }

    private List<AuthorizationPolicy> load() {
        List<AuthorizationPolicy> policies = delegate.policies();
        return policies == null ? List.of() : List.copyOf(policies);
    }

    private record Snapshot(List<AuthorizationPolicy> policies, long expiresAt) {
    }
}
