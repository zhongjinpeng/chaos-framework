package com.chaos.core.schedule;

import com.chaos.core.lock.DistributedLock;
import com.chaos.core.lock.LockHandle;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 框架内部的周期任务（恢复、超时扫描、过期清理等）：单线程、固定间隔、异常不中断后续调度。
 *
 * <p>提供 {@link DistributedLock} 时，每轮先尝试获取锁 {@code chaos:periodic:<名称>}，拿不到说明其他实例正在执行，本轮跳过；
 * 没有分布式锁时每个实例都执行。框架内的周期任务都按版本号条件更新，重复执行结果仍然正确，锁只是避免重复劳动。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class PeriodicTask {

    /**
     * chaos-core 不依赖日志框架，使用 JDK 平台日志；Spring Boot 会把它桥接到应用的日志系统。
     */
    private static final System.Logger LOGGER = System.getLogger(PeriodicTask.class.getName());

    private final String name;

    private final Duration initialDelay;

    private final Duration interval;

    private final Runnable work;

    private final DistributedLock lock;

    private final Duration lockLease;

    private ScheduledExecutorService executor;

    /**
     * 创建周期任务。
     *
     * @param name 名称，用于线程名、锁 key 与日志
     * @param initialDelay 启动后首次执行的延迟
     * @param interval 两轮之间的间隔（上一轮结束后开始计时）
     * @param work 每轮执行的工作
     * @param lock 分布式锁，可为 {@code null}
     * @param lockLease 锁租期，应大于单轮最长耗时
     */
    public PeriodicTask(String name, Duration initialDelay, Duration interval, Runnable work, DistributedLock lock,
            Duration lockLease) {
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.initialDelay = Objects.requireNonNull(initialDelay, "initialDelay must not be null");
        this.interval = Objects.requireNonNull(interval, "interval must not be null");
        this.work = Objects.requireNonNull(work, "work must not be null");
        this.lock = lock;
        this.lockLease = lockLease == null ? Duration.ofMinutes(10) : lockLease;
    }

    /**
     * 启动；重复调用无副作用。
     */
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "chaos-" + name);
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::runOnce, initialDelay.toMillis(), interval.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    /**
     * 停止，等待当前一轮结束（最多 10 秒）。
     */
    public synchronized void stop() {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        executor = null;
    }

    /**
     * 是否运行中。
     *
     * @return 运行中返回 {@code true}
     */
    public synchronized boolean running() {
        return executor != null;
    }

    /**
     * 执行一轮；拿不到分布式锁时跳过。异常只记录日志，不向外抛出。
     *
     * @return 本实例执行了这一轮时返回 {@code true}
     */
    public boolean runOnce() {
        Optional<LockHandle> handle = Optional.empty();
        try {
            if (lock != null) {
                handle = lock.tryLock("chaos:periodic:" + name, Duration.ZERO, lockLease);
                if (handle.isEmpty()) {
                    LOGGER.log(System.Logger.Level.DEBUG,
                            "Periodic task {0} skipped: another instance holds the lock", name);
                    return false;
                }
            }
            work.run();
            return true;
        } catch (Exception ex) {
            // 吞掉异常：抛出会让 ScheduledExecutorService 取消后续调度。
            LOGGER.log(System.Logger.Level.ERROR, "Periodic task " + name + " failed", ex);
            return false;
        } catch (Error ex) {
            // StackOverflowError、NoClassDefFoundError 等同样会取消后续调度，而且没有任何提示，
            // Saga 恢复、超时扫描、审计清理会悄悄停掉。只有 OutOfMemoryError 交给 JVM 处理。
            if (ex instanceof OutOfMemoryError) {
                throw ex;
            }
            LOGGER.log(System.Logger.Level.ERROR, "Periodic task " + name + " failed with error", ex);
            return false;
        } finally {
            try {
                handle.ifPresent(LockHandle::unlock);
            } catch (RuntimeException ex) {
                LOGGER.log(System.Logger.Level.WARNING,
                        "Periodic task " + name + " failed to release distributed lock", ex);
            }
        }
    }

    /**
     * 返回名称。
     *
     * @return 名称
     */
    public String name() {
        return name;
    }
}
