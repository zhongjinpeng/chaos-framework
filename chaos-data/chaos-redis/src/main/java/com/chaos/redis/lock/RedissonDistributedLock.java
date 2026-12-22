package com.chaos.redis.lock;

import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 Redisson 的分布式锁。
 *
 * <p>{@code leaseTime} 为 {@code null}、0 或负数时不设置固定租约，启用 Redisson watchdog 自动续期，
 * 适合执行时间不可预估的任务。显式传入租约时 watchdog 关闭，任务超过租约后锁会被自动释放，
 * 此时释放锁会输出告警，提醒调用方临界区已经失去互斥。</p>
 *
 * <p>锁句柄记录加锁线程 ID。{@link LockHandle#unlock()} 可以在其他线程调用（例如异步回调里释放），
 * 此时按加锁线程 ID 释放锁；否则 watchdog 模式下锁会被无限续期，造成永久泄漏。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedissonDistributedLock implements DistributedLock {

    private static final Logger log = LoggerFactory.getLogger(RedissonDistributedLock.class);

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final ChaosMetrics metrics;

    /**
     * 创建不带 key 前缀的分布式锁。
     */
    public RedissonDistributedLock(RedissonClient redissonClient) {
        this(redissonClient, RedisKeyPrefix.none(), NoopChaosMetrics.instance());
    }

    /**
     * 创建带 key 前缀的分布式锁。
     */
    public RedissonDistributedLock(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this(redissonClient, keyPrefix, NoopChaosMetrics.instance());
    }

    /**
     * 创建带 key 前缀与治理指标上报的分布式锁。
     */
    public RedissonDistributedLock(RedissonClient redissonClient, RedisKeyPrefix keyPrefix, ChaosMetrics metrics) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 尝试获取锁。
     *
     * @param key 锁标识
     * @param waitTime 最大等待时间，{@code null} 表示不等待
     * @param leaseTime 租约时间，{@code null}/非正数表示启用 watchdog 自动续期
     */
    @Override
    public Optional<LockHandle> tryLock(String key, Duration waitTime, Duration leaseTime) {
        String lockKey = keyPrefix.apply(key);
        RLock lock = redissonClient.getLock(lockKey);
        long waitMillis = waitTime == null || waitTime.isNegative() ? 0 : waitTime.toMillis();
        // Redisson 约定 leaseTime = -1 时启用 watchdog。
        long leaseMillis = leaseTime == null || leaseTime.isNegative() || leaseTime.isZero() ? -1 : leaseTime.toMillis();
        try {
            boolean acquired = lock.tryLock(waitMillis, leaseMillis, TimeUnit.MILLISECONDS);
            metrics.increment(ChaosMeterNames.LOCK_ACQUIRE,
                    ChaosMeterNames.TAG_OUTCOME, acquired ? "acquired" : "contended");
            if (acquired) {
                return Optional.of(new RedissonLockHandle(lock, lockKey, Thread.currentThread().threadId()));
            }
            return Optional.empty();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            metrics.increment(ChaosMeterNames.LOCK_ACQUIRE, ChaosMeterNames.TAG_OUTCOME, "interrupted");
            return Optional.empty();
        }
    }

    /**
     * 持锁执行业务逻辑；业务结束时如果锁已因租约到期被释放，输出 ERROR 日志。
     */
    @Override
    public <T> T execute(String key, Duration waitTime, Duration leaseTime, Callable<T> action) throws Exception {
        LockHandle handle = tryLock(key, waitTime, leaseTime)
                .orElseThrow(() -> new IllegalStateException("Failed to acquire lock: " + key));
        try {
            return action.call();
        } finally {
            releaseAfterAction(handle, key, leaseTime);
        }
    }

    /**
     * 业务已经执行完，检查与释放的失败只记录日志：抛出会掩盖业务结果，检查失败也不能跳过释放。
     */
    private static void releaseAfterAction(LockHandle handle, String key, Duration leaseTime) {
        try {
            if (!handle.isHeldByCurrentThread()) {
                log.error("Distributed lock expired before action completed, mutual exclusion may be broken, key={}, "
                        + "leaseTime={}", key, leaseTime);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to check distributed lock ownership after action, releasing anyway, key={}", key, ex);
        }
        try {
            handle.unlock();
        } catch (RuntimeException ex) {
            log.error("Failed to release distributed lock after action, key={}", key, ex);
        }
    }

    private static final class RedissonLockHandle implements LockHandle {

        private final RLock lock;

        private final String lockKey;

        private final long ownerThreadId;

        private final AtomicBoolean released = new AtomicBoolean();

        private RedissonLockHandle(RLock lock, String lockKey, long ownerThreadId) {
            this.lock = lock;
            this.lockKey = lockKey;
            this.ownerThreadId = ownerThreadId;
        }

        /**
         * 释放锁；重复调用静默忽略，锁已因租约过期被释放时只告警，不抛出异常。
         * 在非加锁线程调用时按加锁线程 ID 释放，同时停止该锁的 watchdog 续期。
         * 持有状态查询失败时仍会尝试释放；释放抛出异常后可以再次调用重试。
         */
        @Override
        public void unlock() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            try {
                if (Thread.currentThread().threadId() != ownerThreadId) {
                    unlockOnBehalfOfOwner();
                } else {
                    unlockByOwner();
                }
            } catch (RuntimeException ex) {
                released.set(false);
                throw ex;
            }
        }

        private void unlockByOwner() {
            if (knownNotHeld(lock::isHeldByCurrentThread)) {
                log.warn("Distributed lock is no longer held by current thread (lease expired or already released), key={}",
                        lockKey);
                return;
            }
            try {
                lock.unlock();
            } catch (IllegalMonitorStateException ex) {
                // isHeld 与 unlock 之间租约恰好到期。
                log.warn("Distributed lock expired during unlock, key={}", lockKey);
            }
        }

        private void unlockOnBehalfOfOwner() {
            if (knownNotHeld(() -> lock.isHeldByThread(ownerThreadId))) {
                log.warn("Distributed lock is no longer held by its owner thread (lease expired or already released), "
                        + "key={}", lockKey);
                return;
            }
            try {
                lock.unlockAsync(ownerThreadId).toCompletableFuture().join();
            } catch (CompletionException | CancellationException ex) {
                Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                if (cause instanceof IllegalMonitorStateException) {
                    log.warn("Distributed lock expired during cross-thread unlock, key={}", lockKey);
                    return;
                }
                throw new IllegalStateException("Failed to release distributed lock " + lockKey
                        + " on behalf of owner thread " + ownerThreadId, cause);
            }
        }

        private boolean knownNotHeld(BooleanSupplier held) {
            try {
                return !held.getAsBoolean();
            } catch (RuntimeException ex) {
                log.warn("Failed to check distributed lock ownership, trying to release anyway, key={}", lockKey, ex);
                return false;
            }
        }

        @Override
        public boolean isHeldByCurrentThread() {
            return lock.isHeldByCurrentThread();
        }
    }
}
