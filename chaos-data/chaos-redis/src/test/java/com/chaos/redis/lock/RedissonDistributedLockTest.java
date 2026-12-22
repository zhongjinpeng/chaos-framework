package com.chaos.redis.lock;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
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

    /**
     * 持有状态查询失败时不能跳过释放（watchdog 会一直续期），也不能掩盖已经成功的业务结果。
     */
    @Test
    void executeShouldReleaseAndReturnResultWhenOwnershipCheckFails() throws Exception {
        RedissonClient client = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(client.getLock("order:3")).thenReturn(lock);
        when(lock.tryLock(0L, -1L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenThrow(new IllegalStateException("redis timeout"));

        String result = new RedissonDistributedLock(client).execute("order:3", null, null, () -> "done");

        assertThat(result).isEqualTo("done");
        verify(lock).unlock();
    }

    /**
     * 释放失败不能掩盖业务异常；句柄释放失败后可以重试。
     */
    @Test
    void unlockFailureShouldNotMaskActionAndShouldBeRetryable() throws Exception {
        RedissonClient client = mock(RedissonClient.class);
        RLock lock = mock(RLock.class);
        when(client.getLock("order:4")).thenReturn(lock);
        when(lock.tryLock(0L, -1L, TimeUnit.MILLISECONDS)).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("redis timeout"))
                .doThrow(new IllegalStateException("redis timeout")).doNothing().when(lock).unlock();
        RedissonDistributedLock distributedLock = new RedissonDistributedLock(client);

        assertThatThrownBy(() -> distributedLock.execute("order:4", null, null, () -> {
            throw new IllegalArgumentException("business");
        })).isInstanceOf(IllegalArgumentException.class).hasMessage("business");

        LockHandle handle = distributedLock.tryLock("order:4", null, null).orElseThrow();
        assertThatThrownBy(handle::unlock).hasMessage("redis timeout");
        handle.unlock();
        verify(lock, times(3)).unlock();
    }
}
