package com.chaos.service.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.trace.TraceContext;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * 分布式任务执行器测试。
 */
class DistributedJobRunnerTest {

    private final DistributedLock lock = mock(DistributedLock.class);

    /**
     * 抢不到锁时跳过执行。
     */
    @Test
    void shouldSkipWhenLockHeldByAnotherInstance() {
        when(lock.tryLock(eq("chaos:job:close"), eq(Duration.ZERO), any())).thenReturn(Optional.empty());
        List<String> executed = new ArrayList<>();

        boolean ran = new DistributedJobRunner(lock, "chaos:job:", null, "order").run("close", ctx -> executed.add("x"));

        assertThat(ran).isFalse();
        assertThat(executed).isEmpty();
    }

    /**
     * 抢到锁时应在独立上下文中执行，结束后释放锁并清理上下文。
     */
    @Test
    void shouldRunWithContextAndReleaseLock() {
        LockHandle handle = mock(LockHandle.class);
        when(lock.tryLock(eq("chaos:job:close"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handle));
        List<String> observed = new ArrayList<>();

        boolean ran = new DistributedJobRunner(lock, "chaos:job:", null, "order").run("close", ctx -> {
            observed.add(ctx.executionId());
            observed.add(TraceContext.traceId());
            observed.add(MDC.get(DistributedJobRunner.MDC_JOB_NAME));
        });

        assertThat(ran).isTrue();
        assertThat(observed.get(0)).isNotBlank().isEqualTo(observed.get(1));
        assertThat(observed.get(2)).isEqualTo("close");
        verify(handle).unlock();
        assertThat(RequestContext.current()).isEmpty();
        assertThat(MDC.get(DistributedJobRunner.MDC_JOB_NAME)).isNull();
    }

    /**
     * 安静执行：锁服务或任务失败都不抛出，返回值能区分是否执行成功。
     */
    @Test
    void shouldNotPropagateFailureWhenRunningQuietly() {
        when(lock.tryLock(any(), any(), any())).thenThrow(new IllegalStateException("redis down"));
        List<String> executed = new ArrayList<>();

        assertThat(new DistributedJobRunner(lock, "chaos:job:", null, "order")
                .runQuietly("close", () -> executed.add("x"))).isFalse();
        DistributedJobRunner local = new DistributedJobRunner(null, "chaos:job:", null, "order");
        assertThat(local.runQuietly("close", () -> {
            throw new IllegalStateException("task failed");
        })).isFalse();
        assertThat(executed).isEmpty();
        assertThat(local.runQuietly("close", () -> executed.add("x"))).isTrue();
    }

    /**
     * 任务异常时同样释放锁。
     */
    @Test
    void shouldReleaseLockWhenJobFails() {
        LockHandle handle = mock(LockHandle.class);
        when(lock.tryLock(any(), any(), any())).thenReturn(Optional.of(handle));
        DistributedJobRunner runner = new DistributedJobRunner(lock, "chaos:job:", Duration.ofMinutes(1), "order");

        assertThatThrownBy(() -> runner.run("close", ctx -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        verify(handle).unlock();
    }

    /**
     * 没有分布式锁时本地执行。
     */
    @Test
    void shouldRunLocallyWithoutLock() {
        List<String> executed = new ArrayList<>();

        assertThat(new DistributedJobRunner(null, null, null, null).run("close", ctx -> executed.add("x"))).isTrue();
        assertThat(executed).containsExactly("x");
    }

    @Test
    void cleanupFailurePreservesPrimaryAndRestoresContext() {
        LockHandle handle = mock(LockHandle.class);
        when(lock.tryLock(any(), any(), any())).thenReturn(Optional.of(handle));
        var primary = new IllegalStateException("task");
        var cleanup = new IllegalStateException("unlock");
        org.mockito.Mockito.doThrow(cleanup).when(handle).unlock();
        MDC.put("jobName", "previous");
        try {
            assertThatThrownBy(() -> new DistributedJobRunner(lock, "test:", null, "test")
                    .run("new", ctx -> { throw primary; }))
                    .isSameAs(primary).hasSuppressedException(cleanup);
            assertThat(MDC.get("jobName")).isEqualTo("previous");
        } finally {
            MDC.clear();
        }
    }

    @Test
    void shouldRunForTenantWithScopedLockAndBoundTenantContext() {
        LockHandle handle = mock(LockHandle.class);
        when(lock.tryLock(eq("chaos:job:settle:tenant-a"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handle));
        List<String> observed = new ArrayList<>();

        boolean ran = new DistributedJobRunner(lock, "chaos:job:", null, "billing")
                .runForTenant("tenant-a", "settle", ctx -> observed.add(RequestContext.tenantId()));

        assertThat(ran).isTrue();
        assertThat(observed).containsExactly("tenant-a");
        verify(handle).unlock();
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldRunForMultipleTenantsAndIsolateSingleTenantFailure() {
        LockHandle handleA = mock(LockHandle.class);
        LockHandle handleB = mock(LockHandle.class);
        when(lock.tryLock(eq("chaos:job:settle:t1"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handleA));
        when(lock.tryLock(eq("chaos:job:settle:t2"), eq(Duration.ZERO), any())).thenReturn(Optional.empty());
        when(lock.tryLock(eq("chaos:job:settle:t3"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handleB));
        List<String> executedTenants = new ArrayList<>();
        DistributedJobRunner runner = new DistributedJobRunner(lock, "chaos:job:", null, "billing");

        int executed = runner.runForTenants(List.of("t1", "t2", "t3", "t1"), "settle",
                ctx -> executedTenants.add(RequestContext.tenantId()));

        assertThat(executed).isEqualTo(2);
        assertThat(executedTenants).containsExactly("t1", "t3");

        executedTenants.clear();
        when(lock.tryLock(eq("chaos:job:fail-one:t1"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handleA));
        when(lock.tryLock(eq("chaos:job:fail-one:t3"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handleB));
        assertThatThrownBy(() -> runner.runForTenants(List.of("t1", "t3"), "fail-one", ctx -> {
            String tenant = RequestContext.tenantId();
            executedTenants.add(tenant);
            if ("t1".equals(tenant)) {
                throw new IllegalStateException("t1-boom");
            }
        })).isInstanceOf(IllegalStateException.class).hasMessage("t1-boom");
        assertThat(executedTenants).containsExactly("t1", "t3");
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void shouldSwallowUnlockRuntimeExceptionWhenJobSucceedsAndClearCustomContextBeforeRestore() {
        ThreadLocal<String> customHolder = new ThreadLocal<>();
        ContextPropagation.register(new ContextAccessor<String>() {
            @Override
            public String capture() {
                return customHolder.get();
            }

            @Override
            public Scope restore(String snapshot) {
                String prev = customHolder.get();
                if (snapshot == null) {
                    customHolder.remove();
                } else {
                    customHolder.set(snapshot);
                }
                return () -> {
                    if (prev == null) {
                        customHolder.remove();
                    } else {
                        customHolder.set(prev);
                    }
                };
            }

            @Override
            public void clear() {
                customHolder.remove();
            }
        });

        LockHandle handle = mock(LockHandle.class);
        when(lock.tryLock(eq("chaos:job:sync"), eq(Duration.ZERO), any())).thenReturn(Optional.of(handle));
        org.mockito.Mockito.doThrow(new IllegalStateException("redis unlock timeout")).when(handle).unlock();

        List<String> observedTraces = new ArrayList<>();
        TraceContext.start("0123456789abcdef0123456789abcdef", "0123456789abcdef", "tenant-parent", "u-1", "order");
        try {
            boolean ran = new DistributedJobRunner(lock, "chaos:job:", null, "order").run("sync", ctx -> {
                observedTraces.add(TraceContext.traceId());
                customHolder.set("dirty-job-context");
            });

            assertThat(ran).isTrue();
            assertThat(observedTraces).containsExactly("0123456789abcdef0123456789abcdef");
            assertThat(customHolder.get()).isNull();
            assertThat(TraceContext.traceId()).isEqualTo("0123456789abcdef0123456789abcdef");
            assertThat(RequestContext.tenantId()).isEqualTo("tenant-parent");
        } finally {
            customHolder.remove();
            TraceContext.clear();
        }
    }


    /**
     * 任务很快结束时，若立即释放锁，时钟偏差下其他实例的同一 cron 触发会再次执行；最小持锁时间内应跳过。
     */
    @Test
    void shouldKeepMinimumHoldSoSkewedInstanceSkipsSameTick() {
        ExpiringFakeLock sharedLock = new ExpiringFakeLock();
        List<String> executed = new ArrayList<>();
        DistributedJobRunner instanceA = new DistributedJobRunner(sharedLock, "chaos:job:", null, "order",
                Duration.ofSeconds(5));
        DistributedJobRunner instanceB = new DistributedJobRunner(sharedLock, "chaos:job:", null, "order",
                Duration.ofSeconds(5));

        assertThat(instanceA.run("close", ctx -> executed.add("a"))).isTrue();
        assertThat(instanceB.run("close", ctx -> executed.add("b"))).isFalse();
        assertThat(executed).containsExactly("a");
        assertThat(sharedLock.isHeld("chaos:job:close")).as("执行锁本身应已释放").isFalse();

        sharedLock.advance(Duration.ofSeconds(6));
        assertThat(instanceB.run("close", ctx -> executed.add("b"))).isTrue();
        assertThat(executed).containsExactly("a", "b");
    }

    /**
     * 未配置最小持锁时间（兼容构造器）时，保持执行结束立即释放的原有行为。
     */
    @Test
    void shouldReleaseImmediatelyWithoutMinimumHold() {
        ExpiringFakeLock sharedLock = new ExpiringFakeLock();
        List<String> executed = new ArrayList<>();
        DistributedJobRunner runner = new DistributedJobRunner(sharedLock, "chaos:job:", null, "order");

        assertThat(runner.run("close", ctx -> executed.add("a"))).isTrue();
        assertThat(runner.run("close", ctx -> executed.add("b"))).isTrue();
        assertThat(executed).containsExactly("a", "b");
    }

    /**
     * 按租约过期的非重入内存锁，模拟多实例共享的 Redis 锁。
     */
    private static final class ExpiringFakeLock implements DistributedLock {

        private final java.util.Map<String, Long> expiries = new java.util.HashMap<>();

        private long now = 0;

        void advance(Duration duration) {
            now += duration.toMillis();
        }

        boolean isHeld(String key) {
            Long expiry = expiries.get(key);
            return expiry != null && expiry > now;
        }

        @Override
        public Optional<LockHandle> tryLock(String key, Duration waitTime, Duration leaseTime) {
            if (isHeld(key)) {
                return Optional.empty();
            }
            long lease = leaseTime == null || leaseTime.isZero() ? Long.MAX_VALUE - now : leaseTime.toMillis();
            expiries.put(key, now + lease);
            return Optional.of(new LockHandle() {
                @Override
                public void unlock() {
                    expiries.remove(key);
                }

                @Override
                public boolean isHeldByCurrentThread() {
                    return isHeld(key);
                }
            });
        }
    }
}
