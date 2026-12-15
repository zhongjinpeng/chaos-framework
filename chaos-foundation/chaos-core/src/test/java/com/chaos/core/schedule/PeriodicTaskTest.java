package com.chaos.core.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * {@link PeriodicTask} 单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class PeriodicTaskTest {

    @Test
    void shouldSkipRoundWhenAnotherInstanceHoldsTheLock() {
        AtomicInteger runs = new AtomicInteger();
        AtomicBoolean locked = new AtomicBoolean();
        AtomicInteger unlocks = new AtomicInteger();
        DistributedLock lock = (key, waitTime, leaseTime) -> {
            assertEquals("chaos:periodic:cleanup", key);
            if (!locked.compareAndSet(false, true)) {
                return Optional.empty();
            }
            return Optional.of(handle(() -> {
                unlocks.incrementAndGet();
                locked.set(false);
            }));
        };
        PeriodicTask task = new PeriodicTask("cleanup", Duration.ofHours(1), Duration.ofHours(1), runs::incrementAndGet,
                lock, Duration.ofMinutes(5));

        assertTrue(task.runOnce());
        locked.set(true);
        assertFalse(task.runOnce());
        locked.set(false);
        assertTrue(task.runOnce());

        assertEquals(2, runs.get());
        assertEquals(2, unlocks.get());
    }

    @Test
    void failuresShouldNotEscapeAndLockShouldBeReleased() {
        AtomicInteger unlocks = new AtomicInteger();
        DistributedLock lock = (key, waitTime, leaseTime) -> Optional.of(handle(unlocks::incrementAndGet));
        PeriodicTask task = new PeriodicTask("failing", Duration.ofHours(1), Duration.ofHours(1), () -> {
            throw new IllegalStateException("boom");
        }, lock, null);

        assertFalse(task.runOnce());
        assertEquals(1, unlocks.get());
    }

    @Test
    void errorsShouldNotEscapeSoLaterRoundsStillRun() {
        AtomicInteger unlocks = new AtomicInteger();
        DistributedLock lock = (key, waitTime, leaseTime) -> Optional.of(handle(unlocks::incrementAndGet));
        PeriodicTask task = new PeriodicTask("erroring", Duration.ofHours(1), Duration.ofHours(1), () -> {
            throw new NoClassDefFoundError("com/example/Missing");
        }, lock, null);

        assertFalse(task.runOnce());
        assertEquals(1, unlocks.get());
    }

    @Test
    void shouldRunWithoutLockAndStartStopIdempotently() {
        AtomicInteger runs = new AtomicInteger();
        PeriodicTask task = new PeriodicTask("plain", Duration.ofHours(1), Duration.ofHours(1), runs::incrementAndGet,
                null, null);

        assertTrue(task.runOnce());
        task.start();
        task.start();
        assertTrue(task.running());
        task.stop();
        task.stop();
        assertFalse(task.running());
        assertEquals(1, runs.get());
    }

    @Test
    void unlockFailureShouldNotKillSubsequentScheduledRounds() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        java.util.concurrent.CountDownLatch threeRounds = new java.util.concurrent.CountDownLatch(3);
        DistributedLock shakyUnlock = (key, waitTime, leaseTime) -> Optional.of(handle(() -> {
            throw new IllegalStateException("redis unlock jitter");
        }));
        PeriodicTask task = new PeriodicTask(
                "unlock-jitter",
                Duration.ZERO,
                Duration.ofMillis(10),
                () -> {
                    runs.incrementAndGet();
                    threeRounds.countDown();
                },
                shakyUnlock,
                Duration.ofSeconds(5));
        task.start();
        try {
            assertTrue(threeRounds.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(runs.get() >= 3);
        } finally {
            task.stop();
        }
    }

    private static LockHandle handle(Runnable onUnlock) {
        return new LockHandle() {
            @Override
            public void unlock() {
                onUnlock.run();
            }

            @Override
            public boolean isHeldByCurrentThread() {
                return true;
            }
        };
    }
}
