package com.chaos.core.resilience;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.ContextSnapshot;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * 同步调用弹性执行器：组合并发舱壁、断路器与可选的虚拟线程超时预算。
 *
 * <p>执行顺序：先占用舱壁许可，再申请断路器许可，最后在超时预算内执行调用并把结果计入断路器。</p>
 *
 * <p>关键设计约束：</p>
 * <ul>
 *     <li><strong>舱壁许可跟随真实调用释放。</strong>超时后调用方立即收到 {@link CallTimeoutExceededException}，
 *     但后台线程可能仍在等待下游；许可会转交给后台任务，在它真正结束后才归还。这样下游变慢时，
 *     在途请求数仍然受 {@code maxConcurrentCalls} 约束，不会因为调用方反复超时重进而放大压力。</li>
 *     <li><strong>超时任务会被中断。</strong>任务通过 {@link ExecutorService#submit(Callable)} 提交，
 *     超时后 {@code cancel(true)} 会中断虚拟线程；响应中断的阻塞 IO 会尽快结束并归还许可。</li>
 *     <li><strong>上下文完整传播。</strong>超时路径在新线程上恢复 {@link ContextPropagation} 注册的全部上下文
 *     （trace、MDC、租户、数据权限等），并兼容未注册访问器时的 {@link RequestContext}。</li>
 *     <li><strong>{@link Error} 原样抛出。</strong>{@code OutOfMemoryError} 等致命错误不会被包装成运行时异常。</li>
 * </ul>
 *
 * <p>线程安全：实例无状态，可在多线程间共享。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ResilienceExecutor {

    /**
     * 执行超时预算任务的虚拟线程池；每个任务一个虚拟线程，进程退出时随 JVM 回收。
     */
    private static final ExecutorService VIRTUAL_TIMEOUT_EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final ResilienceRegistry registry;

    /**
     * 创建绑定到指定注册中心的执行器。
     *
     * @param registry 资源保护策略注册中心，不能为空
     */
    public ResilienceExecutor(ResilienceRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
    }

    /**
     * 使用默认失败判定（所有异常都计入断路器失败）执行受保护调用。
     *
     * @param resourceName 受保护资源名称，用于查找舱壁、断路器和超时策略
     * @param action 实际调用
     * @param <T> 返回值类型
     * @return 调用结果
     * @throws BulkheadFullException 舱壁已满
     * @throws CircuitBreakerOpenException 断路器打开
     * @throws CallTimeoutExceededException 超过超时预算
     * @throws Exception 调用本身抛出的异常原样抛出
     */
    public <T> T execute(String resourceName, Callable<T> action) throws Exception {
        return execute(resourceName, action, ex -> true);
    }

    /**
     * 在舱壁、断路器与超时预算保护下执行同步调用。
     *
     * @param resourceName 受保护资源名称
     * @param action 实际调用，不能为空
     * @param failureClassifier 失败判定；返回 {@code false} 的异常不计入断路器失败率，为 {@code null} 时全部计入
     * @param <T> 返回值类型
     * @return 调用结果
     * @throws Exception 同 {@link #execute(String, Callable)}
     */
    public <T> T execute(
            String resourceName,
            Callable<T> action,
            Predicate<Throwable> failureClassifier) throws Exception {
        Objects.requireNonNull(action, "action must not be null");
        Predicate<Throwable> countsAsFailure = failureClassifier == null ? ex -> true : failureClassifier;

        ResilienceRegistry.ResourceGuard guard = registry.guard(resourceName);
        SemaphoreBulkhead bulkhead = guard.bulkhead();
        if (bulkhead != null && !bulkhead.tryAcquire()) {
            registry.recordCall("bulkhead-full");
            throw new BulkheadFullException(resourceName, bulkhead.getMaxConcurrentCalls());
        }
        BulkheadPermit permit = new BulkheadPermit(bulkhead);
        SlidingWindowCircuitBreaker breaker = guard.circuitBreaker();
        long permitEpoch = -1L;
        try {
            permitEpoch = breaker.tryAcquirePermitEpoch();
            if (permitEpoch < 0L) {
                registry.recordCall("circuit-open");
                throw new CircuitBreakerOpenException(resourceName);
            }
            T result = invokeWithOptionalTimeout(resourceName, guard.policy(), action, permit);
            breaker.onSuccess(permitEpoch);
            registry.recordCall("success");
            return result;
        } catch (CallTimeoutExceededException ex) {
            if (permitEpoch >= 0L) {
                breaker.onFailure(permitEpoch);
            }
            registry.recordCall("timeout");
            throw ex;
        } catch (InterruptedException ex) {
            if (permitEpoch >= 0L) {
                breaker.releasePermission(permitEpoch);
            }
            registry.recordCall("cancelled");
            throw ex;
        } catch (Throwable ex) {
            if (permitEpoch >= 0L) {
                if (countsAsFailure.test(ex)) {
                    breaker.onFailure(permitEpoch);
                    registry.recordCall("failure");
                } else {
                    breaker.onSuccess(permitEpoch);
                    registry.recordCall("success");
                }
            }
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(ex);
        } finally {
            // 超时后许可已转交给后台任务，由它在真正结束时归还；其余情况在这里归还。
            permit.releaseUnlessDetached();
        }
    }

    private static <T> T invokeWithOptionalTimeout(
            String resourceName,
            ResiliencePolicy policy,
            Callable<T> action,
            BulkheadPermit permit) throws Exception {
        if (!policy.hasTimeout()) {
            return action.call();
        }
        Duration timeout = policy.callTimeout();
        ContextSnapshot snapshot = ContextPropagation.capture();
        Optional<RequestContextSnapshot> requestContext = RequestContext.current();
        Future<T> future = VIRTUAL_TIMEOUT_EXECUTOR.submit(() -> {
            if (!permit.tryStartTask()) {
                // 调用方已在任务开始前放弃（超时或中断），许可已由调用方归还，不再执行调用。
                return null;
            }
            try {
                // RequestContext 只有在 chaos-trace 注册访问器后才会进入快照，这里兜底直接恢复一次。
                requestContext.ifPresent(RequestContext::set);
                try (ContextAccessor.Scope ignored = ContextPropagation.restore(snapshot)) {
                    return action.call();
                } finally {
                    RequestContext.clear();
                }
            } finally {
                permit.onTaskFinished();
            }
        });
        try {
            return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            permit.detachToTask();
            future.cancel(true);
            throw new CallTimeoutExceededException(resourceName, timeout, ex);
        } catch (InterruptedException ex) {
            permit.detachToTask();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw ex;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof Exception checked) {
                throw checked;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(cause);
        }
    }

    /**
     * 舱壁许可的归属管理。
     *
     * <p>后台任务有四个阶段：{@code NEW}（已提交未开始）、{@code RUNNING}、{@code FINISHED}、
     * {@code ABANDONED}（调用方在任务开始前放弃，任务体永远不会执行）。</p>
     * <ul>
     *     <li>正常情况：调用线程在 finally 中归还许可。</li>
     *     <li>超时或中断且任务尚未开始：调用方把阶段 CAS 为 {@code ABANDONED} 并立即归还。</li>
     *     <li>超时或中断且任务已开始：调用方放手（{@code detached}），由任务结束时归还。双方都"先写自己的状态、
     *     再读对方的状态"（均为 volatile），因此至少有一方负责归还；{@code released} 保证只归还一次。</li>
     * </ul>
     */
    static final class BulkheadPermit {

        private static final int NEW = 0;

        private static final int RUNNING = 1;

        private static final int FINISHED = 2;

        private static final int ABANDONED = 3;

        private final SemaphoreBulkhead bulkhead;

        private final AtomicBoolean released = new AtomicBoolean();

        private final AtomicInteger phase = new AtomicInteger(NEW);

        private volatile boolean detached;

        BulkheadPermit(SemaphoreBulkhead bulkhead) {
            this.bulkhead = bulkhead;
        }

        boolean tryStartTask() {
            return phase.compareAndSet(NEW, RUNNING);
        }

        void onTaskFinished() {
            phase.set(FINISHED);
            if (detached) {
                release();
            }
        }

        void detachToTask() {
            if (phase.compareAndSet(NEW, ABANDONED)) {
                release();
                return;
            }
            detached = true;
            if (phase.get() == FINISHED) {
                release();
            }
        }

        void releaseUnlessDetached() {
            if (!detached) {
                release();
            }
        }

        boolean isReleased() {
            return released.get();
        }

        private void release() {
            if (bulkhead != null && released.compareAndSet(false, true)) {
                bulkhead.release();
            }
        }
    }
}
