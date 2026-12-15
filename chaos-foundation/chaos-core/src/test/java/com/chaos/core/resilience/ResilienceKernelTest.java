package com.chaos.core.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.RecordingChaosMetrics;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * {@link SlidingWindowCircuitBreaker}、{@link SemaphoreBulkhead}、{@link ResilienceRegistry}
 * 与 {@link ResilienceExecutor} 单元测试。
 */
class ResilienceKernelTest {

    @Test
    void shouldTransitionClosedToOpenToHalfOpenToClosedAndBackToOpen() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 4, 4, Duration.ofSeconds(10), 2, 0, null);
        RecordingChaosMetrics metrics = new RecordingChaosMetrics();
        ResilienceRegistry registry = new ResilienceRegistry(
                "feign", policy, Map.of(), metrics, clock::get);
        SlidingWindowCircuitBreaker breaker = registry.guard("order-service").circuitBreaker();

        assertEquals(CircuitState.CLOSED, breaker.getState());
        assertTrue(breaker.tryAcquirePermission());
        breaker.onSuccess();
        assertTrue(breaker.tryAcquirePermission());
        breaker.onSuccess();
        assertTrue(breaker.tryAcquirePermission());
        breaker.onFailure();
        assertTrue(breaker.tryAcquirePermission());
        breaker.onFailure();

        assertEquals(CircuitState.OPEN, breaker.getState());
        assertFalse(breaker.tryAcquirePermission());

        // 冷却期未过前保持 OPEN；冷却期满后进入 HALF_OPEN 并只放行 2 次探测
        clock.addAndGet(Duration.ofSeconds(11).toNanos());
        assertTrue(breaker.tryAcquirePermission());
        assertEquals(CircuitState.HALF_OPEN, breaker.getState());
        assertTrue(breaker.tryAcquirePermission());
        assertFalse(breaker.tryAcquirePermission());

        // 2 次探测全部成功 -> 恢复 CLOSED
        breaker.onSuccess();
        breaker.onSuccess();
        assertEquals(CircuitState.CLOSED, breaker.getState());

        // 再次打满失败率 -> OPEN -> HALF_OPEN -> 探测失败重新 OPEN
        for (int i = 0; i < 4; i++) {
            assertTrue(breaker.tryAcquirePermission());
            breaker.onFailure();
        }
        assertEquals(CircuitState.OPEN, breaker.getState());
        clock.addAndGet(Duration.ofSeconds(11).toNanos());
        assertTrue(breaker.tryAcquirePermission());
        assertTrue(breaker.tryAcquirePermission());
        breaker.onFailure();
        breaker.onSuccess();
        assertEquals(CircuitState.OPEN, breaker.getState());

        long openTransitions = metrics.recorded().stream()
                .filter(item -> item.equals(
                        ChaosMeterNames.RESILIENCE_STATE_TRANSITIONS + "{source,feign,outcome,open}"))
                .count();
        assertEquals(2L, openTransitions);
    }

    @Test
    void shouldEnforceBulkheadTimeoutBudgetAndIgnoreNonResilienceErrors() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 4, 2, Duration.ofSeconds(5), 1, 1, Duration.ofMillis(80));
        RecordingChaosMetrics metrics = new RecordingChaosMetrics();
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy, Map.of(), metrics);
        ResilienceExecutor executor = new ResilienceExecutor(registry);

        // 4xx 等非故障异常不计入断路器失败率
        for (int i = 0; i < 3; i++) {
            assertThrows(IllegalArgumentException.class, () -> executor.execute("svc-a", () -> {
                throw new IllegalArgumentException("client 400");
            }, ex -> !(ex instanceof IllegalArgumentException)));
        }
        assertEquals(CircuitState.CLOSED, registry.guard("svc-a").circuitBreaker().getState());

        // 验证超时预算与 RequestContext 传播
        RequestContext.set(new RequestContextSnapshot("trace-res-1", "span-1", "t1", "u1", "app"));
        try {
            String traceObserved = executor.execute("svc-b", () ->
                    RequestContext.current().map(RequestContextSnapshot::traceId).orElse(""));
            assertEquals("trace-res-1", traceObserved);
        } finally {
            RequestContext.clear();
        }

        assertThrows(CallTimeoutExceededException.class, () -> executor.execute("svc-timeout", () -> {
            Thread.sleep(300);
            return "late";
        }));
        assertTrue(metrics.recorded().contains(
                ChaosMeterNames.RESILIENCE_CALLS + "{source,http-client,outcome,timeout}"));

        // 验证并发舱壁满载快速拒绝
        ResiliencePolicy bulkheadPolicy = new ResiliencePolicy(
                50, 4, 2, Duration.ofSeconds(5), 1, 1, null);
        ResilienceExecutor bhExecutor = new ResilienceExecutor(
                new ResilienceRegistry("feign", bulkheadPolicy));
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<String> first = pool.submit(() -> bhExecutor.execute("svc-bh", () -> {
                inside.countDown();
                release.await(5, TimeUnit.SECONDS);
                return "ok";
            }));
            assertTrue(inside.await(5, TimeUnit.SECONDS));
            assertThrows(BulkheadFullException.class, () -> bhExecutor.execute("svc-bh", () -> "second"));
            release.countDown();
            assertEquals("ok", first.get(5, TimeUnit.SECONDS));
        }
    }

    /**
     * 回归：超时后舱壁许可曾在调用方返回时立即归还，而后台调用仍在运行，导致真实在途数超过上限。
     */
    @Test
    void timedOutCallShouldKeepBulkheadPermitUntilBackgroundTaskFinishes() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                100, 10, 10, Duration.ofSeconds(5), 1, 1, Duration.ofMillis(50));
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy);
        ResilienceExecutor executor = new ResilienceExecutor(registry);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);

        assertThrows(CallTimeoutExceededException.class, () -> executor.execute("slow", () -> {
            try {
                // 模拟不响应中断的阻塞 IO：吞掉中断继续等待。
                boolean released = false;
                while (!released) {
                    try {
                        released = release.await(10, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        // 故意忽略 cancel(true) 的中断，模拟仍在等待下游的阻塞调用。
                    }
                }
                return "late";
            } finally {
                finished.countDown();
            }
        }));
        SemaphoreBulkhead bulkhead = registry.guard("slow").bulkhead();
        assertEquals(1, bulkhead.getActiveCount());
        assertThrows(BulkheadFullException.class, () -> executor.execute("slow", () -> "next"));

        release.countDown();
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (bulkhead.getActiveCount() != 0 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(0, bulkhead.getActiveCount());
        assertEquals("next", executor.execute("slow", () -> "next"));
    }

    /**
     * 任务在开始执行前被放弃时，许可由调用方立即归还，且任务体不再执行。
     */
    @Test
    void permitShouldBeReleasedOnceWhenTaskAbandonedBeforeStart() {
        SemaphoreBulkhead bulkhead = new SemaphoreBulkhead("r", 1);
        assertTrue(bulkhead.tryAcquire());
        ResilienceExecutor.BulkheadPermit permit = new ResilienceExecutor.BulkheadPermit(bulkhead);

        permit.detachToTask();
        permit.releaseUnlessDetached();

        assertTrue(permit.isReleased());
        assertFalse(permit.tryStartTask());
        assertEquals(0, bulkhead.getActiveCount());
    }

    /**
     * 超时路径必须恢复全部已注册的上下文，而不仅是 RequestContext。
     */
    @Test
    void timeoutPathShouldPropagateRegisteredContexts() throws Exception {
        ThreadLocal<String> tenant = new ThreadLocal<>();
        com.chaos.core.context.ContextPropagation.register(new TestTenantAccessor(tenant));
        ResilienceExecutor executor = new ResilienceExecutor(new ResilienceRegistry("feign", new ResiliencePolicy(
                50, 4, 2, Duration.ofSeconds(5), 1, 0, Duration.ofSeconds(2))));
        tenant.set("tenant-42");
        try {
            assertEquals("tenant-42", executor.execute("ctx", tenant::get));
        } finally {
            tenant.remove();
        }
    }

    /**
     * {@link Error} 必须原样抛出，不能被包装成 RuntimeException 后被业务 catch 吞掉。
     */
    @Test
    void errorsShouldPropagateUnwrapped() {
        ResilienceExecutor direct = new ResilienceExecutor(new ResilienceRegistry("feign", ResiliencePolicy.defaults()));
        assertThrows(StackOverflowError.class, () -> direct.execute("err", () -> {
            throw new StackOverflowError("boom");
        }));
        ResilienceExecutor timed = new ResilienceExecutor(new ResilienceRegistry("feign", new ResiliencePolicy(
                50, 4, 2, Duration.ofSeconds(5), 1, 0, Duration.ofSeconds(2))));
        assertThrows(StackOverflowError.class, () -> timed.execute("err", () -> {
            throw new StackOverflowError("boom");
        }));
    }

    private record TestTenantAccessor(ThreadLocal<String> holder)
            implements com.chaos.core.context.ContextAccessor<String> {

        @Override
        public String capture() {
            return holder.get();
        }

        @Override
        public Scope restore(String value) {
            String previous = holder.get();
            holder.set(value);
            return () -> {
                if (previous == null) {
                    holder.remove();
                } else {
                    holder.set(previous);
                }
            };
        }

        @Override
        public void clear() {
            holder.remove();
        }
    }
}
