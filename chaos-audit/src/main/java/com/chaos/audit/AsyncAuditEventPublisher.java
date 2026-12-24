package com.chaos.audit;

import com.chaos.audit.tx.TransactionalAuditDeferral;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 异步审计事件发布器。
 *
 * <p>审计事件此前一律在请求线程内同步发布。配合 {@code chaos-audit-jdbc} 时，每次登录、每次权限拒绝
 * 都是一次 inline 数据库写入：扫描器批量打未授权接口、或登录风暴时，既放大了请求延迟，
 * 也把审计写入变成了可被外部触发的放大点。</p>
 *
 * <p>本实现把发布放到单独的守护线程上，请求线程只做一次入队。</p>
 *
 * <p><b>有界队列且满时丢弃</b>：审计重要，但不能重要到让业务请求排队等数据库。队列满说明下游已经跟不上，
 * 此时阻塞业务只会把下游故障放大成全站故障。丢弃的事件计入 {@code chaos.audit.events{outcome="dropped"}}
 * 并按固定间隔打告警日志，运维据此扩容或降级，而不是靠请求超时来发现。合规场景要求零丢失时，
 * 应把 {@code chaos.audit.async.enabled} 关掉走同步写入，或换成 MQ 实现。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class AsyncAuditEventPublisher implements AuditEventPublisher, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AsyncAuditEventPublisher.class);

    private static final Duration DROP_LOG_INTERVAL = Duration.ofMinutes(1);

    /**
     * 停止时等待队列排空的时长上限。
     */
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(5);

    private final AuditEventPublisher overflowFallback;

    private final AuditEventPublisher delegate;

    private final BlockingQueue<AuditEvent> queue;

    private final ChaosMetrics metrics;

    private final Thread worker;

    private final AtomicLong dropped = new AtomicLong();

    private volatile long lastDropLogNanos = System.nanoTime() - DROP_LOG_INTERVAL.toNanos();

    private volatile boolean running = true;

    /**
     * 创建异步发布器并立即启动工作线程。
     *
     * @param delegate 真正执行写入的发布器
     * @param queueCapacity 队列容量
     * @param metrics 治理指标上报端口，可为 {@code null}
     */
    public AsyncAuditEventPublisher(AuditEventPublisher delegate, int queueCapacity, ChaosMetrics metrics) {
        this(delegate, queueCapacity, metrics, null);
    }

    /**
     * 创建带降级发布器的异步发布器并立即启动工作线程。
     *
     * @param delegate 真正执行写入的发布器
     * @param queueCapacity 队列容量
     * @param metrics 治理指标上报端口，可为 {@code null}
     * @param overflowFallback 队列满（或已停止）时在调用线程同步接收被丢弃事件的发布器，通常是日志发布器；
     *                         为 {@code null} 时直接丢弃。它必须足够轻量且不能阻塞
     * @since 4.4.0
     */
    public AsyncAuditEventPublisher(AuditEventPublisher delegate, int queueCapacity, ChaosMetrics metrics,
            AuditEventPublisher overflowFallback) {
        this.overflowFallback = overflowFallback;
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
        this.queue = new ArrayBlockingQueue<>(Math.max(queueCapacity, 1));
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.worker = new Thread(this::drainLoop, "chaos-audit-publisher");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /**
     * 入队；队列满时丢弃并计数，绝不阻塞调用线程。
     *
     * <p>SUCCESS 事件在调用线程处于业务事务中时，延迟到事务提交后再入队；事务回滚时不产生 SUCCESS 审计。
     * FAILURE/DENIED 事件立即入队，不受业务回滚影响。</p>
     */
    @Override
    public void publish(AuditEvent event) {
        if (event == null) {
            return;
        }
        if (event.outcome() == AuditOutcome.SUCCESS
                && TransactionalAuditDeferral.isAvailable()
                && TransactionalAuditDeferral.deferIfInTransaction(event, this::enqueue)) {
            return;
        }
        enqueue(event);
    }

    private void enqueue(AuditEvent event) {
        if (!running || !queue.offer(event)) {
            recordDrop(event);
            return;
        }
        metrics.increment(ChaosMeterNames.AUDIT_EVENTS, ChaosMeterNames.TAG_OUTCOME, "queued");
        // close() 把 running 置为 false 并排空队列之后，才完成 offer 的事件没有人再消费。
        // 入队成功后复查一次：已停止且事件仍在队列里，就由当前线程补写。
        if (!running && queue.remove(event)) {
            publishSafely(event);
        }
    }

    /**
     * 返回当前排队条数（测试和诊断用）。
     */
    public int queueSize() {
        return queue.size();
    }

    /**
     * 返回累计丢弃条数（测试和诊断用）。
     */
    public long droppedCount() {
        return dropped.get();
    }

    /**
     * 优雅停止工作线程，等待在途与排队审计事件排空后再兜底补写剩余事件。
     */
    @Override
    public void close() {
        running = false;
        try {
            worker.join(SHUTDOWN_TIMEOUT.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            worker.interrupt();
        }
        // 超时后仍在队列里的事件在当前线程兜底补写，避免优雅停机丢掉最后一批审计。
        List<AuditEvent> remaining = new ArrayList<>();
        queue.drainTo(remaining);
        remaining.forEach(this::publishSafely);
    }

    private void drainLoop() {
        while (running || !queue.isEmpty()) {
            try {
                AuditEvent event = queue.poll(200, TimeUnit.MILLISECONDS);
                if (event != null) {
                    publishSafely(event);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * 单条事件写入失败不能让工作线程退出，否则之后所有审计都静默消失。
     */
    private void publishSafely(AuditEvent event) {
        try {
            boolean published = delegate.publishWithOutcome(event);
            metrics.increment(ChaosMeterNames.AUDIT_EVENTS, ChaosMeterNames.TAG_OUTCOME,
                    published ? "published" : "failed");
        } catch (RuntimeException ex) {
            metrics.increment(ChaosMeterNames.AUDIT_EVENTS, ChaosMeterNames.TAG_OUTCOME, "failed");
            log.warn("Failed to publish audit event, action={}, exceptionType={}", event.action(), ex.getClass().getName());
        } catch (Error ex) {
            // StackOverflowError、LinkageError 等同样只影响这一条事件；放过它会让唯一的工作线程退出，
            // 之后的审计全部堆积丢弃。OutOfMemoryError 照常抛出，交给 JVM 处理。
            if (ex instanceof OutOfMemoryError) {
                throw ex;
            }
            metrics.increment(ChaosMeterNames.AUDIT_EVENTS, ChaosMeterNames.TAG_OUTCOME, "failed");
            log.error("Failed to publish audit event, action={}, errorType={}", event.action(), ex.getClass().getName());
        }
    }

    private void recordDrop(AuditEvent event) {
        if (overflowFallback != null) {
            try {
                // 降级到日志发布器：审计表里没有这条，但日志里还能查到，不是无痕丢失。
                overflowFallback.publish(event);
            } catch (RuntimeException ex) {
                log.warn("Audit overflow fallback failed, action={}, exceptionType={}",
                        event.action(), ex.getClass().getName());
            }
        }
        long total = dropped.incrementAndGet();
        metrics.increment(ChaosMeterNames.AUDIT_EVENTS, ChaosMeterNames.TAG_OUTCOME, "dropped");
        long now = System.nanoTime();
        if (now - lastDropLogNanos >= DROP_LOG_INTERVAL.toNanos()) {
            lastDropLogNanos = now;
            log.warn("Audit queue is full, {} events dropped so far{}; "
                    + "increase chaos.audit.async.queue-capacity or speed up the audit sink", total,
                    overflowFallback == null ? "" : " (written to the fallback publisher instead)");
        }
    }
}
