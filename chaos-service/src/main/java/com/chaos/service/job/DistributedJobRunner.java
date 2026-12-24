package com.chaos.service.job;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.ContextSnapshot;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import com.chaos.trace.TraceContext;
import com.chaos.trace.TraceContextSnapshot;
import com.chaos.trace.log.MdcSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.util.ClassUtils;

/**
 * 带分布式互斥和执行上下文的任务执行器。
 *
 * <p>Spring {@code @Scheduled} 在每个实例上都会触发，N 个实例会执行 N 次。在调度方法里通过该执行器运行任务：</p>
 * <pre>{@code
 * @Scheduled(cron = "0 0/5 * * * ?")
 * public void closeTimeoutOrders() {
 *     jobRunner.run("order-close-timeout", context -> orderService.closeTimeoutOrders());
 * }
 * }</pre>
 *
 * <p>执行流程：</p>
 * <ol>
 *     <li>以 {@code key-prefix + jobName} 抢锁，不等待；抢不到说明其他实例正在执行，本次跳过；</li>
 *     <li>为本次执行生成独立 traceId，并在 MDC 写入 {@code jobName}，保证日志可串联（若 {@code chaos-trace}
 *     不在类路径中则自动降级为纯 {@link RequestContext} 与 SLF4J {@link MDC} 隔离，不抛类加载异常）；</li>
 *     <li>执行结束后释放锁并恢复线程原有全部上下文，避免调度线程复用时串用上一次的 trace 或租户信息。</li>
 * </ol>
 *
 * <p>最小持锁时间（{@code minHoldTime}，类似 ShedLock 的 {@code lockAtLeastFor}）：任务执行很快时，若结束后立即释放锁，
 * 各实例之间的时钟偏差会让其他实例的同一个调度触发点在锁释放后抢到锁并再次执行。配置大于 0 的最小持锁时间后，
 * 抢到执行锁的实例会再获取一把 {@code lockKey + ":min-hold"} 的固定租约锁且不主动释放，租约到期前其他实例的触发都会跳过。
 * 该值应大于实例间可能的最大时钟偏差、小于任务的最短调度间隔。</p>
 *
 * <p>未配置 {@link DistributedLock} 时退化为本地执行并在启动时告警，多实例部署会重复执行；
 * 生产模式下自动装配会把它作为生产安全检查项（放行名称 {@code local-job-runner}）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DistributedJobRunner {

    /**
     * MDC 中的任务名 key。
     */
    public static final String MDC_JOB_NAME = "jobName";

    private static final Logger log = LoggerFactory.getLogger(DistributedJobRunner.class);

    private static final boolean TRACE_PRESENT = ClassUtils.isPresent(
            "com.chaos.trace.TraceContext", DistributedJobRunner.class.getClassLoader());

    private final DistributedLock distributedLock;

    private final String keyPrefix;

    private final Duration leaseTime;

    private final String appName;

    private final Duration minHoldTime;

    /**
     * 创建任务执行器。
     *
     * @param distributedLock 分布式锁；为 {@code null} 时本地执行
     * @param keyPrefix 锁 key 前缀
     * @param leaseTime 锁租约；{@code null} 时启用锁实现的自动续期（Redisson watchdog）
     * @param appName 应用名，写入执行上下文
     */
    public DistributedJobRunner(DistributedLock distributedLock, String keyPrefix, Duration leaseTime, String appName) {
        this(distributedLock, keyPrefix, leaseTime, appName, Duration.ZERO);
    }

    /**
     * 创建带最小持锁时间的任务执行器。
     *
     * @param distributedLock 分布式锁；为 {@code null} 时本地执行
     * @param keyPrefix 锁 key 前缀
     * @param leaseTime 锁租约；{@code null} 时启用锁实现的自动续期（Redisson watchdog）
     * @param appName 应用名，写入执行上下文
     * @param minHoldTime 最小持锁时间；{@code null}、0 或负数表示执行结束立即释放
     */
    public DistributedJobRunner(DistributedLock distributedLock, String keyPrefix, Duration leaseTime, String appName,
            Duration minHoldTime) {
        this.distributedLock = distributedLock;
        this.keyPrefix = keyPrefix == null ? "chaos:job:" : keyPrefix;
        this.leaseTime = leaseTime;
        this.appName = appName == null ? "" : appName;
        this.minHoldTime = minHoldTime == null || minHoldTime.isNegative() ? Duration.ZERO : minHoldTime;
        if (distributedLock == null) {
            log.warn("No DistributedLock bean found, scheduled jobs run without mutual exclusion and will be executed "
                    + "once per instance in multi-instance deployments");
        }
    }

    /**
     * 是否配置了分布式锁；为 {@code false} 时任务只在本地执行，多实例部署会重复执行。
     *
     * @return 配置了分布式锁返回 {@code true}
     * @since 4.4.0
     */
    public boolean hasDistributedLock() {
        return distributedLock != null;
    }

    /**
     * 执行无参数任务。
     *
     * @param jobName 任务名称
     * @param executor 任务执行逻辑
     * @return 本实例实际执行了任务返回 {@code true}，因其他实例持锁而跳过返回 {@code false}
     */
    public boolean run(String jobName, JobExecutor executor) {
        return run(jobName, Map.of(), executor);
    }

    /**
     * 执行任务，失败时只记录错误日志，不向调用方抛出异常，等待下一次触发。
     *
     * <p>适合 {@code @Scheduled} 方法与启动时的校准：数据库或 Redis 暂时不可用时不影响应用启动与其他任务。</p>
     *
     * @param jobName 任务名称，多个服务共用 Redis 时须带服务前缀
     * @param task 任务执行逻辑
     * @return 本实例执行成功返回 {@code true}；因其他实例持锁而跳过，或执行失败返回 {@code false}
     */
    public boolean runQuietly(String jobName, Runnable task) {
        try {
            return run(jobName, context -> task.run());
        } catch (RuntimeException ex) {
            log.error("Scheduled job failed: {}", jobName, ex);
            return false;
        }
    }

    /**
     * 执行带参数任务。
     *
     * @param jobName 任务名称
     * @param parameters 任务运行参数
     * @param executor 任务执行逻辑
     * @return 本实例实际执行了任务返回 {@code true}，因其他实例持锁而跳过返回 {@code false}
     */
    public boolean run(String jobName, Map<String, String> parameters, JobExecutor executor) {
        return executeInternal(null, jobName, parameters, executor);
    }

    /**
     * 按租户执行无参数任务：分布式锁 key 追加租户后缀，并在执行期间绑定租户上下文。
     *
     * @param tenantId 租户标识
     * @param jobName 任务名称
     * @param executor 任务执行逻辑
     * @return 本实例实际执行了该租户任务返回 {@code true}，因其他实例持锁而跳过返回 {@code false}
     */
    public boolean runForTenant(String tenantId, String jobName, JobExecutor executor) {
        return runForTenant(tenantId, jobName, Map.of(), executor);
    }

    /**
     * 按租户执行带参数任务：分布式锁 key 为 {@code keyPrefix + jobName + ":" + tenantId}，
     * 并在执行期间绑定 {@link RequestContext#setTenantId(String)}。
     *
     * @param tenantId 租户标识
     * @param jobName 任务名称
     * @param parameters 任务运行参数
     * @param executor 任务执行逻辑
     * @return 本实例实际执行了该租户任务返回 {@code true}，因其他实例持锁而跳过返回 {@code false}
     */
    public boolean runForTenant(String tenantId, String jobName, Map<String, String> parameters, JobExecutor executor) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        return executeInternal(tenantId.trim(), jobName, parameters, executor);
    }

    /**
     * 依次为一组租户执行无参数任务。单个租户失败不会阻断后续租户执行，全部租户尝试完成后抛出首个异常。
     *
     * @param tenantIds 租户标识集合
     * @param jobName 任务名称
     * @param executor 任务执行逻辑
     * @return 本实例实际执行的租户数
     */
    public int runForTenants(Collection<String> tenantIds, String jobName, JobExecutor executor) {
        return runForTenants(tenantIds, jobName, Map.of(), executor);
    }

    /**
     * 依次为一组租户执行带参数任务。单个租户失败不会阻断后续租户执行，全部租户尝试完成后抛出首个异常。
     *
     * @param tenantIds 租户标识集合
     * @param jobName 任务名称
     * @param parameters 任务运行参数
     * @param executor 任务执行逻辑
     * @return 本实例实际执行的租户数
     */
    public int runForTenants(Collection<String> tenantIds, String jobName, Map<String, String> parameters,
            JobExecutor executor) {
        Objects.requireNonNull(tenantIds, "tenantIds must not be null");
        if (jobName == null || jobName.isBlank()) {
            throw new IllegalArgumentException("jobName must not be blank");
        }
        Objects.requireNonNull(executor, "executor must not be null");
        Set<String> normalizedTenants = new LinkedHashSet<>();
        for (String tenantId : tenantIds) {
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("tenantIds must not contain blank values");
            }
            normalizedTenants.add(tenantId.trim());
        }
        int executed = 0;
        RuntimeException firstFailure = null;
        for (String tenantId : normalizedTenants) {
            try {
                if (executeInternal(tenantId, jobName, parameters, executor)) {
                    executed++;
                }
            } catch (RuntimeException ex) {
                if (firstFailure == null) {
                    firstFailure = ex;
                } else if (firstFailure != ex) {
                    firstFailure.addSuppressed(ex);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
        return executed;
    }

    private boolean executeInternal(String tenantId, String jobName, Map<String, String> parameters,
            JobExecutor executor) {
        if (jobName == null || jobName.isBlank()) {
            throw new IllegalArgumentException("jobName must not be blank");
        }
        Objects.requireNonNull(executor, "executor must not be null");
        String lockKey = tenantId == null ? keyPrefix + jobName : keyPrefix + jobName + ":" + tenantId;
        LockHandle handle = null;
        if (distributedLock != null) {
            Optional<LockHandle> acquired = distributedLock.tryLock(lockKey, Duration.ZERO, leaseTime);
            if (acquired.isEmpty()) {
                log.debug("Job skipped because another instance holds the lock, jobName={}, tenantId={}",
                        jobName, tenantId);
                return false;
            }
            handle = acquired.get();
            if (!minHoldTime.isZero() && !acquireMinimumHold(lockKey, jobName, tenantId, handle)) {
                return false;
            }
        }
        ContextSnapshot previousContext = null;
        AutoCloseable traceGuard = null;
        Throwable primaryFailure = null;
        try {
            previousContext = ContextPropagation.capture();
            traceGuard = TRACE_PRESENT
                    ? TraceBridge.enter(jobName, tenantId, appName)
                    : FallbackTraceBridge.enter(jobName, tenantId, appName);
            if (tenantId != null) {
                RequestContext.setTenantId(tenantId);
            }
            String executionId = TRACE_PRESENT
                    ? TraceBridge.currentTraceId()
                    : RequestContext.current().map(RequestContextSnapshot::traceId).orElse("");
            JobExecutionContext context = new JobExecutionContext(jobName, executionId, parameters, Instant.now());
            long start = System.nanoTime();
            log.info("Job started, jobName={}, tenantId={}, executionId={}", jobName, tenantId, context.executionId());
            executor.execute(context);
            log.info("Job finished, jobName={}, tenantId={}, costMs={}",
                    jobName, tenantId, (System.nanoTime() - start) / 1_000_000);
            return true;
        } catch (RuntimeException | Error ex) {
            primaryFailure = ex;
            log.error("Job failed, jobName={}, tenantId={}", jobName, tenantId, ex);
            throw ex;
        } finally {
            try {
                if (handle != null) {
                    handle.unlock();
                }
            } catch (RuntimeException cleanupFailure) {
                log.warn("Failed to unlock distributed job lock, jobName={}, tenantId={}, lockKey={}",
                        jobName, tenantId, lockKey, cleanupFailure);
                if (primaryFailure != null && cleanupFailure != primaryFailure) {
                    primaryFailure.addSuppressed(cleanupFailure);
                }
            } catch (Error cleanupFailure) {
                if (primaryFailure == null) {
                    throw cleanupFailure;
                }
                if (cleanupFailure != primaryFailure) {
                    primaryFailure.addSuppressed(cleanupFailure);
                }
            } finally {
                ContextPropagation.clearAll();
                try {
                    if (traceGuard != null) {
                        traceGuard.close();
                    }
                } catch (Exception ignored) {
                    // 仅恢复内存上下文，不会抛出受检异常
                } finally {
                    if (previousContext != null) {
                        ContextPropagation.restore(previousContext);
                    }
                }
            }
        }
    }

    /**
     * 获取最小持锁锁：固定租约、不主动释放，到期自动失效。获取失败说明其他实例刚在最小持锁时间内执行过，
     * 释放执行锁并跳过本次触发。
     */
    private boolean acquireMinimumHold(String lockKey, String jobName, String tenantId, LockHandle handle) {
        boolean held;
        try {
            held = distributedLock.tryLock(lockKey + ":min-hold", Duration.ZERO, minHoldTime).isPresent();
        } catch (RuntimeException | Error ex) {
            releaseQuietly(handle, lockKey);
            throw ex;
        }
        if (!held) {
            releaseQuietly(handle, lockKey);
            log.debug("Job skipped because it ran on another instance within min-hold-time, jobName={}, tenantId={}",
                    jobName, tenantId);
        }
        return held;
    }

    private static void releaseQuietly(LockHandle handle, String lockKey) {
        try {
            handle.unlock();
        } catch (RuntimeException ex) {
            log.warn("Failed to unlock distributed job lock, lockKey={}", lockKey, ex);
        }
    }

    private static final class TraceBridge {

        private TraceBridge() {
        }

        static AutoCloseable enter(String jobName, String tenantId, String appName) {
            TraceContextSnapshot previous = TraceContext.capture();
            String existingTraceId = TraceContext.traceId();
            if (existingTraceId == null || existingTraceId.isBlank()) {
                TraceContext.start(null, null, tenantId, null, appName);
            } else {
                String effectiveTenant = tenantId != null ? tenantId : RequestContext.tenantId();
                String effectiveApp = (appName != null && !appName.isEmpty()) ? appName : RequestContext.appName();
                TraceContext.start(existingTraceId, null, effectiveTenant, RequestContext.userId(), effectiveApp);
            }
            MdcSupport.putIfNotBlank(MDC_JOB_NAME, jobName);
            return () -> TraceContext.restore(previous);
        }

        static String currentTraceId() {
            return TraceContext.traceId();
        }
    }

    private static final class FallbackTraceBridge {

        private FallbackTraceBridge() {
        }

        static AutoCloseable enter(String jobName, String tenantId, String appName) {
            String previousJob = MDC.get(MDC_JOB_NAME);
            String previousTenant = MDC.get("tenantId");
            String existingTraceId = RequestContext.current().map(RequestContextSnapshot::traceId).orElse("");
            String randomHex = UUID.randomUUID().toString().replace("-", "");
            String traceId = existingTraceId.isBlank() ? randomHex : existingTraceId;
            String spanId = randomHex.substring(0, 16);
            String effectiveTenant = tenantId != null ? tenantId : RequestContext.tenantId();
            String effectiveApp = (appName != null && !appName.isEmpty()) ? appName : RequestContext.appName();
            RequestContext.set(new RequestContextSnapshot(
                    traceId, spanId, effectiveTenant, RequestContext.userId(), effectiveApp));
            MDC.put(MDC_JOB_NAME, jobName);
            if (tenantId != null && !tenantId.isBlank()) {
                MDC.put("tenantId", tenantId);
            }
            return () -> {
                if (previousJob == null) {
                    MDC.remove(MDC_JOB_NAME);
                } else {
                    MDC.put(MDC_JOB_NAME, previousJob);
                }
                if (previousTenant == null) {
                    MDC.remove("tenantId");
                } else {
                    MDC.put("tenantId", previousTenant);
                }
            };
        }
    }
}
