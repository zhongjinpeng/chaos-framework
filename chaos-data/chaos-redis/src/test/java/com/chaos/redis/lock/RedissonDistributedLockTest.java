package com.chaos.redis.lock;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.lock.LockHandle;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.redisson.api.RFuture;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

/**
 * {@link RedissonDistributedLock} 单元测试。
 */
class RedissonDistributedLockTest {

    /**
     * 在非加锁线程调用 unlock 时必须按加锁线程 ID 释放锁，否则 watchdog 会无限续期导致锁泄漏。
     */
    @Test
    @SuppressWarnings("unchecked")
    void unlockFromAnotherThreadShouldReleaseOnBehalfOfOwner() throws Exception {
        RedissonClient client = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(client.getLock("order:1")).thenReturn(lock);
        when(lock.tryLock(0L, -1L, TimeUnit.MILLISECONDS)).thenReturn(true);
        long ownerThreadId = Thread.currentThread().threadId();
        when(lock.isHeldByThread(ownerThreadId)).thenReturn(true);
        RFuture<Void> future = mock(RFuture.class);
        when(future.toCompletableFuture()).thenReturn(CompletableFuture.completedFuture(null));
        when(lock.unlockAsync(ownerThreadId)).thenReturn(future);

        LockHandle handle = new RedissonDistributedLock(client).tryLock("order:1", Duration.ZERO, null).orElseThrow();
        Thread other = Thread.ofPlatform().start(handle::unlock);
        other.join();
        handle.unlock();

        verify(lock, times(1)).unlockAsync(eq(ownerThreadId));
        verify(lock, never()).unlock();
    }

    /**
     * 加锁线程自身释放时仍走同步 unlock。
     */
    @Test
    void unlockFromOwnerThreadShouldUseRegularUnlock() throws Exception {
        RedissonClient client = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(client.getLock("order:2")).thenReturn(lock);
        when(lock.tryLock(0L, 5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        LockHandle handle = new RedissonDistributedLock(client)
                .tryLock("order:2", null, Duration.ofSeconds(5)).orElseThrow();
        handle.unlock();

        verify(lock).unlock();
        verify(lock, never()).unlockAsync(anyLong());
    }
}
