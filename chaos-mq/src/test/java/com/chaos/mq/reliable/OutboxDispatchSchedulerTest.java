package com.chaos.mq.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * outbox 调度器测试。
 */
class OutboxDispatchSchedulerTest {

    private final ReliableMessageDispatcher dispatcher = mock(ReliableMessageDispatcher.class);

    /**
     * 本轮抢到消息时应继续派发，直到抢不到或达到轮数上限；多实例竞争时只抢到部分也不能提前结束本轮。
     */
    @Test
    void shouldKeepDispatchingWhileMessagesAreClaimed() {
        when(dispatcher.dispatchDueMessages(anyInt())).thenReturn(10, 3, 2, 0);
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher, settings());

        scheduler.dispatchSafely();

        verify(dispatcher, times(4)).dispatchDueMessages(10);
    }

    /**
     * 派发异常不能向外抛出，否则调度线程会终止。
     */
    @Test
    void shouldSwallowDispatchFailure() {
        when(dispatcher.dispatchDueMessages(anyInt())).thenThrow(new IllegalStateException("table not found"));
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher, settings());

        assertThatCode(scheduler::dispatchSafely).doesNotThrowAnyException();
        assertThatCode(scheduler::cleanupSafely).doesNotThrowAnyException();
    }

    /**
     * NoClassDefFoundError 这类 Error 也不能向外抛出：scheduleWithFixedDelay 遇到异常会取消后续全部调度。
     */
    @Test
    void shouldSurviveLinkageErrorAndKeepDispatching() {
        when(dispatcher.dispatchDueMessages(anyInt()))
                .thenThrow(new NoClassDefFoundError("com/acme/Missing"))
                .thenReturn(0);
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher, settings());

        assertThatCode(scheduler::dispatchSafely).doesNotThrowAnyException();
        scheduler.dispatchSafely();

        verify(dispatcher, times(2)).dispatchDueMessages(10);
    }

    /**
     * 虚拟机级错误无法恢复，继续上抛。
     */
    @Test
    void shouldRethrowVirtualMachineError() {
        when(dispatcher.dispatchDueMessages(anyInt())).thenThrow(new OutOfMemoryError("simulated"));
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher, settings());

        org.assertj.core.api.Assertions.assertThatThrownBy(scheduler::dispatchSafely)
                .isInstanceOf(OutOfMemoryError.class);
    }

    /**
     * 启动和停止应幂等。
     */
    @Test
    void shouldStartAndStop() {
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher, settings());

        scheduler.start();
        scheduler.start();
        assertThat(scheduler.isRunning()).isTrue();
        scheduler.stop();
        scheduler.stop();
        assertThat(scheduler.isRunning()).isFalse();
    }

    /**
     * 配置分布式锁时，抢锁失败应跳过清理，抢锁成功应在清理后释放锁。
     */
    @Test
    void shouldCoordinateCleanupWithOptionalDistributedLock() {
        DistributedLock missedLock = (key, waitTime, leaseTime) -> Optional.empty();
        OutboxDispatchScheduler skippedScheduler = new OutboxDispatchScheduler(dispatcher, settings(), missedLock);
        skippedScheduler.cleanupSafely();
        verify(dispatcher, never()).purgeSentMessages(any(), anyInt());

        AtomicBoolean unlocked = new AtomicBoolean();
        DistributedLock acquiredLock = (key, waitTime, leaseTime) -> Optional.of(new LockHandle() {
            @Override
            public void unlock() {
                unlocked.set(true);
            }

            @Override
            public boolean isHeldByCurrentThread() {
                return !unlocked.get();
            }
        });
        OutboxDispatchScheduler activeScheduler = new OutboxDispatchScheduler(dispatcher, settings(), acquiredLock);
        activeScheduler.cleanupSafely();
        verify(dispatcher, times(1)).purgeSentMessages(Duration.ofDays(7), 100);
        assertThat(unlocked).isTrue();

        DistributedLock failingUnlock = (key, waitTime, leaseTime) -> Optional.of(new LockHandle() {
            @Override
            public void unlock() {
                throw new IllegalStateException("lock lease already expired in Redis");
            }

            @Override
            public boolean isHeldByCurrentThread() {
                return false;
            }
        });
        OutboxDispatchScheduler unlockErrorScheduler =
                new OutboxDispatchScheduler(dispatcher, settings(), failingUnlock);
        assertThatCode(unlockErrorScheduler::cleanupSafely).doesNotThrowAnyException();
    }

    /**
     * 清理任务卡住（大批量删除）时派发仍要继续：两者不能共用一个线程。
     */
    @Test
    void shouldKeepDispatchingWhileCleanupIsBlocked() throws Exception {
        java.util.concurrent.CountDownLatch cleanupStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseCleanup = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch dispatchedWhileBlocked = new java.util.concurrent.CountDownLatch(2);
        when(dispatcher.purgeSentMessages(any(), anyInt())).thenAnswer(invocation -> {
            cleanupStarted.countDown();
            releaseCleanup.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return 0;
        });
        when(dispatcher.dispatchDueMessages(anyInt())).thenAnswer(invocation -> {
            if (cleanupStarted.getCount() == 0) {
                dispatchedWhileBlocked.countDown();
            }
            return 0;
        });
        OutboxDispatchScheduler scheduler = new OutboxDispatchScheduler(dispatcher,
                new OutboxDispatchScheduler.Settings(Duration.ZERO, Duration.ofMillis(10), 10, 1,
                        true, Duration.ofMillis(10), Duration.ofDays(7), 100));
        try {
            scheduler.start();
            scheduler.cleanupTask().orElseThrow().start();
            assertThat(cleanupStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(dispatchedWhileBlocked.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseCleanup.countDown();
            scheduler.close();
        }
    }

    private static OutboxDispatchScheduler.Settings settings() {
        return new OutboxDispatchScheduler.Settings(Duration.ofHours(1), Duration.ofSeconds(1), 10, 5,
                true, Duration.ofHours(1), Duration.ofDays(7), 100);
    }
}
