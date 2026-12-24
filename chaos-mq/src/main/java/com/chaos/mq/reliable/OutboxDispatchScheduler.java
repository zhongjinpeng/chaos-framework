package com.chaos.mq.reliable;

import com.chaos.core.lock.DistributedLock;
import com.chaos.core.schedule.PeriodicTask;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * outbox 定时派发与清理调度器。
 *
 * <p>派发使用独立的单线程调度器，而不是依赖 {@code @EnableScheduling}：引入 MQ starter 的应用未必开启了 Spring 调度，
 * 没人调用 {@link ReliableMessageDispatcher#dispatchDueMessages(int)} 时消息会永远停在 PENDING。</p>
 *
 * <p>已发送消息的清理是单独的框架周期任务 {@link #cleanupTask()}（线程 {@code chaos-outbox-cleanup}，大批量删除时不阻塞派发），
 * 由调用方启动和停止（Spring 中由 {@code chaos-autoconfigure} 接入生命周期）；{@link #start()} 只启动派发。</p>
 *
 * <p>多实例部署时每个实例都会运行调度器，依赖仓储的原子 claim 保证同一消息只被一个实例发送。
 * 一轮派发抢到消息时立即进入下一轮，避免积压时仍按固定间隔慢慢消化。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class OutboxDispatchScheduler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(OutboxDispatchScheduler.class);

    /**
     * 周期任务名；分布式锁 key 为 {@code chaos:periodic:outbox-cleanup}，与此前版本一致。
     */
    private static final String CLEANUP_TASK_NAME = "outbox-cleanup";

    private static final Duration CLEANUP_LOCK_LEASE = Duration.ofMinutes(10);

    private final ReliableMessageDispatcher dispatcher;

    private final Settings settings;

    /**
     * 清理任务单独一个线程：大批量删除已发送消息时不能占用派发线程，否则清理期间所有消息都停止派发。
     */
    private final PeriodicTask cleanupTask;

    private ScheduledExecutorService executor;

    /**
     * 创建调度器。
     */
    public OutboxDispatchScheduler(ReliableMessageDispatcher dispatcher, Settings settings) {
        this(dispatcher, settings, null);
    }

    /**
     * 创建带可选清理分布式锁的调度器。
     *
     * @param dispatcher 消息派发器
     * @param settings 调度参数
     * @param cleanupLock 可选分布式锁；提供时每轮仅一个实例执行 SENT 消息清理
     */
    public OutboxDispatchScheduler(
            ReliableMessageDispatcher dispatcher,
            Settings settings,
            DistributedLock cleanupLock) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        this.settings = Objects.requireNonNull(settings, "settings must not be null");
        this.cleanupTask = new PeriodicTask(CLEANUP_TASK_NAME, settings.cleanupInterval(), settings.cleanupInterval(),
                this::purgeSentMessages, cleanupLock, CLEANUP_LOCK_LEASE);
    }

    /**
     * 启动派发任务；清理任务见 {@link #cleanupTask()}。
     */
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "chaos-outbox-dispatcher");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::dispatchSafely,
                settings.initialDelay().toMillis(), settings.interval().toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 已发送消息清理的周期任务；未开启清理时为空。配置了分布式锁时每轮仅持锁实例执行。
     *
     * @return 清理任务，由调用方启动和停止
     * @since 3.0.0
     */
    public Optional<PeriodicTask> cleanupTask() {
        return settings.cleanupEnabled() ? Optional.of(cleanupTask) : Optional.empty();
    }

    /**
     * 停止调度，等待当前批次结束。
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
     * 调度器是否运行中。
     */
    public synchronized boolean isRunning() {
        return executor != null;
    }

    /**
     * 停止派发，并停止由调用方启动的清理任务（未启动时无副作用）。
     */
    @Override
    public void close() {
        stop();
        cleanupTask.stop();
    }

    /**
     * 执行一轮派发；只要上一轮抢到了消息就继续派发，最多连续 {@code maxRoundsPerTick} 轮。
     *
     * <p>多实例竞争时某一轮可能只抢到部分消息，不能据此判断积压已经清空，因此直到抢不到消息才结束。</p>
     */
    void dispatchSafely() {
        try {
            int rounds = 0;
            while (dispatcher.dispatchDueMessages(settings.batchSize()) > 0
                    && ++rounds < settings.maxRoundsPerTick()) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
            }
        } catch (RuntimeException ex) {
            // 表不存在、数据库不可用等异常不能终止调度线程，否则恢复后也不会再派发。
            log.warn("Outbox dispatch round failed: {}", ex.getMessage(), ex);
        } catch (VirtualMachineError ex) {
            // 内存耗尽等虚拟机级错误无法在这里恢复，记录后继续上抛。
            log.error("Outbox dispatch round hit a fatal JVM error, dispatcher thread stops", ex);
            throw ex;
        } catch (Error ex) {
            // NoClassDefFoundError、LinkageError 等若上抛，scheduleWithFixedDelay 会取消后续全部调度，
            // 消息将永远停在 PENDING 且没有任何日志；记录后等待下一轮。
            log.error("Outbox dispatch round failed with an Error, will retry on next tick: {}", ex.toString(), ex);
        }
    }

    /**
     * 执行一次已发送消息清理；配置了分布式锁时仅由持锁实例执行，异常只记录日志。
     */
    void cleanupSafely() {
        cleanupTask.runOnce();
    }

    private void purgeSentMessages() {
        int deleted;
        int rounds = 0;
        do {
            deleted = dispatcher.purgeSentMessages(settings.retention(), settings.cleanupBatchSize());
        } while (deleted >= settings.cleanupBatchSize() && ++rounds < settings.maxRoundsPerTick());
    }

    /**
     * 调度参数。
     *
     * @param initialDelay 启动后首次派发延迟
     * @param interval 两轮派发之间的间隔
     * @param batchSize 每轮抢占条数
     * @param maxRoundsPerTick 满批时单次调度最多连续派发的轮数
     * @param cleanupEnabled 是否清理已发送消息
     * @param cleanupInterval 清理间隔
     * @param retention 已发送消息保留时长
     * @param cleanupBatchSize 每批删除条数
     */
    public record Settings(
            Duration initialDelay,
            Duration interval,
            int batchSize,
            int maxRoundsPerTick,
            boolean cleanupEnabled,
            Duration cleanupInterval,
            Duration retention,
            int cleanupBatchSize
    ) {

        /**
         * 规范化调度参数。
         */
        public Settings {
            initialDelay = nonNegative(initialDelay, Duration.ofSeconds(10));
            interval = positive(interval, Duration.ofSeconds(1));
            batchSize = Math.max(batchSize, 1);
            maxRoundsPerTick = Math.max(maxRoundsPerTick, 1);
            cleanupInterval = positive(cleanupInterval, Duration.ofHours(1));
            retention = nonNegative(retention, Duration.ofDays(7));
            cleanupBatchSize = Math.max(cleanupBatchSize, 1);
        }

        private static Duration positive(Duration value, Duration defaultValue) {
            return value == null || value.isNegative() || value.isZero() ? defaultValue : value;
        }

        private static Duration nonNegative(Duration value, Duration defaultValue) {
            return value == null || value.isNegative() ? defaultValue : value;
        }
    }
}
