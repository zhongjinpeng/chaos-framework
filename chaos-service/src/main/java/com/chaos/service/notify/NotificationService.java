package com.chaos.service.notify;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.service.context.TraceContextTaskDecorator;
import com.chaos.service.retry.RetryExecutor;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按渠道发送通知，支持可选重试与异步上下文传播发送。
 *
 * <p>同步发送：调用方在事务提交后发送（{@code TransactionalSideEffects}），避免事务回滚后通知已经发出；
 * 必须送达的通知使用 {@link #sendReliably(Notification)}；也可配置 {@link RetryExecutor} 对瞬时网络抖动做有界重试。
 * 异步发送（{@link #sendAsync(Notification)}）会自动捕获并传播当前 trace、租户与用户上下文。</p>
 *
 * <p>异步发送有背压：同时在发送的通知不超过 {@link AsyncLimits#maxConcurrency()}，超出的在内存里排队，
 * 排队数达到 {@link AsyncLimits#queueCapacity()} 后新的异步发送被拒绝——返回的句柄以
 * {@link NotificationRejectedException} 异常完成，同时打 WARN 日志并计入指标（outcome=rejected），不会静默丢弃。
 * 排队的通知只在内存里，进程退出即丢失；不能丢的通知用 {@link #sendReliably(Notification)}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final Map<String, NotificationChannel> channels;

    private final ChaosMetrics metrics;

    private final RetryExecutor retryExecutor;

    private final Executor asyncExecutor;

    private final NotificationOutbox outbox;

    private final TraceContextTaskDecorator taskDecorator = new TraceContextTaskDecorator();

    private final AsyncLimits asyncLimits;

    private final ReentrantLock asyncLock = new ReentrantLock();

    /**
     * 等待发送的异步任务，受 {@link #asyncLock} 保护。
     */
    private final ArrayDeque<Runnable> asyncQueue = new ArrayDeque<>();

    /**
     * 正在发送的异步任务数，受 {@link #asyncLock} 保护。
     */
    private int asyncRunning;

    /**
     * 异步发送的并发与排队上限。
     *
     * @param maxConcurrency 同时发送的通知数上限，至少为 1
     * @param queueCapacity 等待发送的通知数上限，0 表示不排队（并发已满时直接拒绝）
     * @since 4.4.0
     */
    public record AsyncLimits(int maxConcurrency, int queueCapacity) {

        /**
         * 默认上限：64 个并发、排队 1024 条。
         */
        public static final AsyncLimits DEFAULT = new AsyncLimits(64, 1024);

        /**
         * 校验上限。
         */
        public AsyncLimits {
            if (maxConcurrency < 1) {
                throw new IllegalArgumentException("maxConcurrency must be at least 1");
            }
            if (queueCapacity < 0) {
                throw new IllegalArgumentException("queueCapacity must not be negative");
            }
        }
    }

    /**
     * 创建通知服务。
     *
     * @param channels 渠道，名称不能重复
     */
    public NotificationService(List<NotificationChannel> channels) {
        this(channels, null, null, null);
    }

    /**
     * 创建带指标的通知服务。
     *
     * @param channels 渠道，名称不能重复
     * @param metrics 治理指标，可为 {@code null}
     */
    public NotificationService(List<NotificationChannel> channels, ChaosMetrics metrics) {
        this(channels, metrics, null, null);
    }

    /**
     * 创建支持可选重试与异步执行器的通知服务。
     *
     * @param channels 渠道，名称不能重复
     * @param metrics 治理指标，可为 {@code null}
     * @param retryExecutor 可选重试执行器；为 {@code null} 时单次直发
     * @param asyncExecutor 异步发送执行器；为 {@code null} 时每次发送使用一个虚拟线程
     */
    public NotificationService(
            List<NotificationChannel> channels,
            ChaosMetrics metrics,
            RetryExecutor retryExecutor,
            Executor asyncExecutor) {
        this(channels, metrics, retryExecutor, asyncExecutor, null);
    }

    /**
     * 创建支持可靠发送的通知服务。
     *
     * @param channels 渠道，名称不能重复
     * @param metrics 治理指标，可为 {@code null}
     * @param retryExecutor 可选重试执行器；为 {@code null} 时单次直发
     * @param asyncExecutor 异步发送执行器；为 {@code null} 时每次发送使用一个虚拟线程
     * @param outbox 可靠通知的保存端口；为 {@code null} 时不能调用 {@link #sendReliably(Notification)}
     * @since 4.4.0
     */
    public NotificationService(
            List<NotificationChannel> channels,
            ChaosMetrics metrics,
            RetryExecutor retryExecutor,
            Executor asyncExecutor,
            NotificationOutbox outbox) {
        this(channels, metrics, retryExecutor, asyncExecutor, outbox, AsyncLimits.DEFAULT);
    }

    /**
     * 创建指定异步并发与排队上限的通知服务。
     *
     * @param channels 渠道，名称不能重复
     * @param metrics 治理指标，可为 {@code null}
     * @param retryExecutor 可选重试执行器；为 {@code null} 时单次直发
     * @param asyncExecutor 异步发送执行器；为 {@code null} 时每次发送使用一个虚拟线程
     * @param outbox 可靠通知的保存端口；为 {@code null} 时不能调用 {@link #sendReliably(Notification)}
     * @param asyncLimits 异步发送的并发与排队上限；为 {@code null} 时使用 {@link AsyncLimits#DEFAULT}
     * @since 4.4.0
     */
    public NotificationService(
            List<NotificationChannel> channels,
            ChaosMetrics metrics,
            RetryExecutor retryExecutor,
            Executor asyncExecutor,
            NotificationOutbox outbox,
            AsyncLimits asyncLimits) {
        Objects.requireNonNull(channels, "channels must not be null");
        this.asyncLimits = asyncLimits == null ? AsyncLimits.DEFAULT : asyncLimits;
        this.channels = channels.stream().collect(Collectors.toUnmodifiableMap(NotificationChannel::name,
                Function.identity()));
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.retryExecutor = retryExecutor;
        this.asyncExecutor = asyncExecutor == null
                ? command -> Thread.ofVirtual().name("chaos-notify").start(command)
                : asyncExecutor;
        this.outbox = outbox;
    }

    /**
     * 同步发送通知（若配置了 {@link RetryExecutor} 则自动按策略重试，且重试期间保持同一幂等键）。
     *
     * @param notification 通知
     * @throws IllegalArgumentException 渠道未注册
     * @throws NotificationException 发送失败
     */
    public void send(Notification notification) {
        NotificationChannel channel = resolveChannel(notification);
        Notification prepared = ensureIdempotencyKeyForRetry(notification);
        try {
            if (retryExecutor != null) {
                retryExecutor.execute(() -> {
                    channel.send(prepared);
                    return null;
                });
            } else {
                channel.send(prepared);
            }
        } catch (RuntimeException ex) {
            metrics.increment(ChaosMeterNames.NOTIFICATIONS, "channel", channel.name(), ChaosMeterNames.TAG_OUTCOME,
                    "failed");
            throw ex;
        }
        metrics.increment(ChaosMeterNames.NOTIFICATIONS, "channel", channel.name(), ChaosMeterNames.TAG_OUTCOME, "sent");
    }

    /**
     * 异步发送通知，自动传播调用线程的 trace、租户与用户上下文。
     *
     * <p>并发已满时排队等待；排队也满时不发送，返回的句柄以 {@link NotificationRejectedException} 异常完成。</p>
     *
     * @param notification 通知
     * @return 完成句柄，异常（含被拒绝）可通过 {@link CompletableFuture#exceptionally} 处理
     * @throws IllegalArgumentException 渠道未注册时在调用线程立即抛出
     */
    public CompletableFuture<Void> sendAsync(Notification notification) {
        NotificationChannel channel = resolveChannel(notification);
        Notification prepared = ensureIdempotencyKeyForRetry(notification);
        CompletableFuture<Void> future = new CompletableFuture<>();
        Runnable decorated = taskDecorator.decorate(() -> {
            try {
                send(prepared);
                future.complete(null);
            } catch (Throwable ex) {
                future.completeExceptionally(ex);
            }
        });
        Runnable task = () -> {
            try {
                decorated.run();
            } finally {
                asyncTaskFinished();
            }
        };
        boolean startNow;
        asyncLock.lock();
        try {
            if (asyncRunning < asyncLimits.maxConcurrency()) {
                asyncRunning++;
                startNow = true;
            } else if (asyncQueue.size() < asyncLimits.queueCapacity()) {
                asyncQueue.addLast(() -> dispatchAsync(task, future));
                return future;
            } else {
                startNow = false;
            }
        } finally {
            asyncLock.unlock();
        }
        if (!startNow) {
            metrics.increment(ChaosMeterNames.NOTIFICATIONS, "channel", channel.name(), ChaosMeterNames.TAG_OUTCOME,
                    "rejected");
            log.warn("Async notification rejected, channel={}: {} sending and {} queued have reached the limits",
                    channel.name(), asyncLimits.maxConcurrency(), asyncLimits.queueCapacity());
            future.completeExceptionally(new NotificationRejectedException(
                    "async notification rejected: " + asyncLimits.maxConcurrency() + " sending and "
                            + asyncLimits.queueCapacity() + " queued have reached the limits"));
            return future;
        }
        dispatchAsync(task, future);
        return future;
    }

    /**
     * 把已占用并发名额的任务交给执行器；执行器拒绝时归还名额并让句柄失败。
     */
    private void dispatchAsync(Runnable task, CompletableFuture<Void> future) {
        try {
            asyncExecutor.execute(task);
        } catch (RuntimeException ex) {
            future.completeExceptionally(ex);
            asyncTaskFinished();
        }
    }

    /**
     * 一个异步任务结束：有排队任务时把名额直接交给下一个，否则归还名额。
     */
    private void asyncTaskFinished() {
        Runnable next;
        asyncLock.lock();
        try {
            next = asyncQueue.pollFirst();
            if (next == null) {
                asyncRunning--;
            }
        } finally {
            asyncLock.unlock();
        }
        if (next != null) {
            next.run();
        }
    }

    /**
     * 可靠发送：在当前事务中保存通知，事务提交后由后台发送，失败按 outbox 的策略重试，超过次数进入死信。
     *
     * <p>应在业务事务内调用，业务回滚时通知不会发出。每个接收方单独保存和重试。投递语义是至少一次，
     * 接收方可能收到重复通知，可用幂等键（属性 {@code idempotencyKey}，未传时自动生成）去重。
     * 通知内容和接收方会明文保存到 outbox 表，不要用它发送验证码等敏感内容。</p>
     *
     * @param notification 通知
     * @throws IllegalArgumentException 渠道未注册
     * @throws IllegalStateException 没有启用可靠发送
     * @since 4.4.0
     */
    public void sendReliably(Notification notification) {
        resolveChannel(notification);
        if (outbox == null) {
            throw new IllegalStateException("reliable notification is not enabled: add chaos-mq with a JDBC outbox"
                    + " and set chaos.service.notify.outbox-enabled=true");
        }
        Notification prepared = withIdempotencyKey(notification);
        for (String recipient : prepared.recipients()) {
            outbox.save(new Notification(prepared.channel(), List.of(recipient), prepared.subject(),
                    prepared.content(), prepared.attributes()));
        }
    }

    /**
     * 是否注册了指定渠道。
     *
     * @param channel 渠道名
     * @return 已注册时返回 {@code true}
     */
    public boolean supports(String channel) {
        return channels.containsKey(channel);
    }

    private NotificationChannel resolveChannel(Notification notification) {
        Objects.requireNonNull(notification, "notification must not be null");
        NotificationChannel channel = channels.get(notification.channel());
        if (channel == null) {
            throw new IllegalArgumentException("notification channel " + notification.channel()
                    + " is not registered; available: " + channels.keySet());
        }
        return channel;
    }

    private Notification ensureIdempotencyKeyForRetry(Notification notification) {
        return retryExecutor == null ? notification : withIdempotencyKey(notification);
    }

    private static Notification withIdempotencyKey(Notification notification) {
        Map<String, String> attrs = notification.attributes();
        if (attrs.containsKey(WebhookNotificationChannel.ATTR_IDEMPOTENCY_KEY)
                || attrs.containsKey(ChaosHeaders.IDEMPOTENCY_KEY)) {
            return notification;
        }
        Map<String, String> enriched = new LinkedHashMap<>(attrs);
        enriched.put(WebhookNotificationChannel.ATTR_IDEMPOTENCY_KEY, UUID.randomUUID().toString());
        return new Notification(
                notification.channel(),
                notification.recipients(),
                notification.subject(),
                notification.content(),
                enriched);
    }
}
