package com.chaos.web.push;

import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 本实例上的 SSE 长连接登记表：按租户与用户投递消息，定期发送心跳，清理断开的连接。
 *
 * <p>具备以下保护：</p>
 * <ul>
 *     <li>单用户最多保留 {@code maxConnectionsPerUser} 个连接（多个浏览器标签页），超过时关闭最早的连接；</li>
 *     <li>单实例全局连接上限 {@code maxTotalConnections}（默认 {@value #DEFAULT_MAX_TOTAL_CONNECTIONS}），超出时以 429 拒绝；</li>
 *     <li>每个连接一个有界待发队列（{@value #PER_CONNECTION_QUEUE_CAPACITY} 条）与单写者串行投递：同一连接的消息
 *     严格按入队顺序写出，同一时刻最多一个投递线程在写该连接；不同连接各自在虚拟线程中并行写出，
 *     半死连接的阻塞写不会占满投递线程；单连接写出异常立即摘除，写出卡住超过
 *     {@code max(30s, 3 × 心跳间隔)} 的连接在心跳时摘除，避免阻塞心跳调度器或 Redis 监听线程；</li>
 *     <li>心跳按连接合并：一个连接最多挂起一次心跳，不占用消息队列容量；</li>
 *     <li>慢客户端队列已满等原因丢弃的消息计入 {@link ChaosMeterNames#PUSH_DROPPED}，标签
 *     {@link ChaosMeterNames#TAG_REASON}（{@code queue-full} / {@code rejected} / {@code stalled}）。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SseConnectionRegistry implements AutoCloseable {

    /**
     * 单实例默认全局最大 SSE 连接数。
     */
    public static final int DEFAULT_MAX_TOTAL_CONNECTIONS = 10_000;

    /**
     * 单个连接允许挂起的最大待发消息数，超出的消息被丢弃并计数。
     */
    public static final int PER_CONNECTION_QUEUE_CAPACITY = 256;

    /**
     * 单次写出被判定为卡住的最短时长；实际阈值取它与三倍心跳间隔中的较大者。
     */
    private static final long MIN_STALL_THRESHOLD_MILLIS = 30_000L;

    private static final int MAX_BATCH_PER_DRAIN = 64;

    private static final String REASON_QUEUE_FULL = "queue-full";

    private static final String REASON_REJECTED = "rejected";

    private static final String REASON_STALLED = "stalled";

    private static final Logger LOGGER = LoggerFactory.getLogger(SseConnectionRegistry.class);

    private final Map<String, Deque<ManagedConnection>> connections = new ConcurrentHashMap<>();

    private final Map<SseEmitter, ManagedConnection> byEmitter = new ConcurrentHashMap<>();

    private final AtomicInteger activeConnections = new AtomicInteger();

    private final Duration connectionTimeout;

    private final int maxConnectionsPerUser;

    private final int maxTotalConnections;

    private final ChaosMetrics metrics;

    private final ScheduledExecutorService heartbeat;

    private final ExecutorService deliveryExecutor;

    private final long stallThresholdNanos;

    /**
     * 创建登记表并订阅推送转发（使用默认全局连接上限 {@value #DEFAULT_MAX_TOTAL_CONNECTIONS}）。
     *
     * @param pushRelay 推送转发
     * @param connectionTimeout 单个连接的最长时长，到期后由客户端自动重连
     * @param heartbeatInterval 心跳间隔，应小于代理的空闲超时
     * @param maxConnectionsPerUser 同一用户的最大连接数
     */
    public SseConnectionRegistry(
            PushRelay pushRelay,
            Duration connectionTimeout,
            Duration heartbeatInterval,
            int maxConnectionsPerUser) {
        this(pushRelay, connectionTimeout, heartbeatInterval, maxConnectionsPerUser, DEFAULT_MAX_TOTAL_CONNECTIONS);
    }

    /**
     * 创建带全局最大连接数保护的登记表并订阅推送转发。
     *
     * @param pushRelay 推送转发
     * @param connectionTimeout 单个连接的最长时长，到期后由客户端自动重连
     * @param heartbeatInterval 心跳间隔，应小于代理的空闲超时
     * @param maxConnectionsPerUser 同一用户的最大连接数
     * @param maxTotalConnections 本实例允许同时保持的全局最大连接数
     */
    public SseConnectionRegistry(
            PushRelay pushRelay,
            Duration connectionTimeout,
            Duration heartbeatInterval,
            int maxConnectionsPerUser,
            int maxTotalConnections) {
        this(pushRelay, connectionTimeout, heartbeatInterval, maxConnectionsPerUser, maxTotalConnections, null);
    }

    /**
     * 创建带全局最大连接数保护与丢弃计数的登记表并订阅推送转发。
     *
     * @param pushRelay 推送转发
     * @param connectionTimeout 单个连接的最长时长，到期后由客户端自动重连
     * @param heartbeatInterval 心跳间隔，应小于代理的空闲超时
     * @param maxConnectionsPerUser 同一用户的最大连接数
     * @param maxTotalConnections 本实例允许同时保持的全局最大连接数
     * @param metrics 治理指标端口，为 {@code null} 时不上报
     */
    public SseConnectionRegistry(
            PushRelay pushRelay,
            Duration connectionTimeout,
            Duration heartbeatInterval,
            int maxConnectionsPerUser,
            int maxTotalConnections,
            ChaosMetrics metrics) {
        Objects.requireNonNull(pushRelay, "pushRelay must not be null");
        this.connectionTimeout = Objects.requireNonNull(connectionTimeout, "connectionTimeout must not be null");
        Objects.requireNonNull(heartbeatInterval, "heartbeatInterval must not be null");
        this.maxConnectionsPerUser = Math.max(maxConnectionsPerUser, 1);
        this.maxTotalConnections = Math.max(maxTotalConnections, 1);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        // 每次投递一个虚拟线程：Servlet 输出流是阻塞写，半死连接的写出会卡到 TCP 写超时，
        // 有界平台线程池会被少数慢客户端占满，导致所有用户的推送与心跳停顿；单写者由 draining 标记保证
        this.deliveryExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("chaos-sse-delivery-", 0).factory());
        long interval = Math.max(1L, heartbeatInterval.toMillis());
        this.stallThresholdNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(MIN_STALL_THRESHOLD_MILLIS, interval * 3));
        this.heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "chaos-sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        heartbeat.scheduleWithFixedDelay(this::sendHeartbeat, interval, interval, TimeUnit.MILLISECONDS);
        pushRelay.subscribe(this::deliver);
    }

    /**
     * 为当前用户建立连接。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @return SSE 连接
     */
    public SseEmitter connect(String tenantId, String userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        String key = key(tenantId, userId);
        Deque<ManagedConnection> existingQueue = connections.get(key);
        if (existingQueue != null) {
            while (existingQueue.size() >= maxConnectionsPerUser) {
                ManagedConnection evicted = existingQueue.pollFirst();
                if (evicted != null) {
                    closeConnection(evicted);
                }
            }
        }
        if (!tryReserveGlobalSlot()) {
            throw new ChaosException(CommonErrorCode.TOO_MANY_REQUESTS, "SSE connection limit exceeded");
        }
        SseEmitter emitter = new SseEmitter(connectionTimeout.toMillis());
        sendConnected(emitter);
        ManagedConnection entry = new ManagedConnection(key, emitter);
        byEmitter.put(emitter, entry);
        List<ManagedConnection> evicted = new ArrayList<>();
        connections.compute(key, (ignored, current) -> {
            Deque<ManagedConnection> queue = current == null ? new ConcurrentLinkedDeque<>() : current;
            queue.addLast(entry);
            while (queue.size() > maxConnectionsPerUser) {
                ManagedConnection oldest = queue.pollFirst();
                if (oldest != null) {
                    evicted.add(oldest);
                }
            }
            return queue;
        });
        for (ManagedConnection oldest : evicted) {
            closeConnection(oldest);
        }
        Runnable cleanup = () -> remove(key, entry);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
        return emitter;
    }

    /**
     * 放弃一个由 {@link #connect(String, String)} 创建但未能交给 Spring MVC 的连接（如建连后补发查询抛出异常）。
     *
     * <p>此时容器不会初始化该 {@link SseEmitter}，完成/超时/错误回调都不会触发，必须由调用方显式释放，
     * 否则连接槽位与其挂起消息会一直泄漏。重复调用无副作用。</p>
     *
     * @param emitter 由本登记表创建的连接
     */
    public void abandon(SseEmitter emitter) {
        if (emitter == null) {
            return;
        }
        ManagedConnection entry = byEmitter.get(emitter);
        if (entry != null) {
            remove(entry.key, entry);
        }
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
            // 未初始化或已关闭的连接重复完成时忽略
        }
    }

    /**
     * 本实例当前的活跃连接数。
     *
     * @return 连接数
     */
    public int connectionCount() {
        return activeConnections.get();
    }

    /**
     * 返回本实例允许的最大全局连接数。
     *
     * @return 全局最大连接数
     */
    public int maxTotalConnections() {
        return maxTotalConnections;
    }

    /**
     * 主动断开指定租户下某个用户的全部在线 SSE 连接（如账号封禁、强制下线）。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识
     * @return 实际关闭的连接数
     */
    public int disconnectUser(String tenantId, String userId) {
        if (userId == null || userId.isBlank()) {
            return 0;
        }
        Deque<ManagedConnection> removed = connections.remove(key(tenantId, userId));
        return closeAll(removed);
    }

    /**
     * 主动断开指定租户下的全部在线 SSE 连接（如租户冻结或停用）。
     *
     * @param tenantId 租户标识
     * @return 实际关闭的连接数
     */
    public int disconnectTenant(String tenantId) {
        String prefix = (tenantId == null ? "" : tenantId) + "\u0000";
        int disconnected = 0;
        List<String> keys = new ArrayList<>();
        for (String existingKey : connections.keySet()) {
            if (existingKey.startsWith(prefix)) {
                keys.add(existingKey);
            }
        }
        for (String matchedKey : keys) {
            disconnected += closeAll(connections.remove(matchedKey));
        }
        return disconnected;
    }

    /**
     * 向单个刚重连的 {@link SseEmitter} 异步补发断线期间遗漏的消息。
     *
     * <p>补发消息插入该连接待发队列的队首并保持原有顺序，先于建连后到达的实时消息写出；补发不受单连接队列容量限制。</p>
     *
     * @param emitter 目标连接
     * @param messages 待补发消息列表
     */
    public void replay(SseEmitter emitter, List<PushMessage> messages) {
        if (emitter == null || messages == null || messages.isEmpty()) {
            return;
        }
        List<PushMessage> events = new ArrayList<>(messages.size());
        for (PushMessage message : messages) {
            if (message != null) {
                events.add(message);
            }
        }
        if (events.isEmpty()) {
            return;
        }
        ManagedConnection entry = byEmitter.get(emitter);
        if (entry != null) {
            synchronized (entry) {
                if (entry.released.get()) {
                    return;
                }
                ListIterator<PushMessage> iterator = events.listIterator(events.size());
                while (iterator.hasPrevious()) {
                    entry.pending.addFirst(iterator.previous());
                }
            }
            scheduleDrain(entry);
            return;
        }
        submitDelivery(() -> {
            for (PushMessage message : events) {
                try {
                    emitter.send(buildEvent(message));
                } catch (IOException | RuntimeException ex) {
                    emitter.completeWithError(ex);
                    break;
                }
            }
        });
    }

    /**
     * 投递给本实例上匹配的连接；由推送转发回调。
     *
     * @param message 消息
     */
    void deliver(PushMessage message) {
        if (message == null) {
            return;
        }
        if (message.userId() != null) {
            String targetKey = key(message.tenantId(), message.userId());
            enqueueAll(connections.get(targetKey), message);
            return;
        }
        String tenantPrefix = message.tenantId() + "\u0000";
        connections.forEach((entryKey, userConnections) -> {
            if (entryKey.startsWith(tenantPrefix)) {
                enqueueAll(userConnections, message);
            }
        });
    }

    /**
     * 停止心跳、等待已提交投递任务排空并关闭全部连接。
     */
    @Override
    public void close() {
        heartbeat.shutdownNow();
        deliveryExecutor.shutdown();
        try {
            if (!deliveryExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                deliveryExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            deliveryExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        connections.values().forEach(this::closeAll);
        connections.clear();
        byEmitter.clear();
        activeConnections.set(0);
    }

    /**
     * 首个注释事件让响应头立即发出，否则浏览器在第一条消息或心跳前一直处于连接中。
     * 此时连接尚未交给 Spring MVC，内容只是缓存，不会阻塞。
     */
    private static void sendConnected(SseEmitter emitter) {
        try {
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void enqueueAll(Deque<ManagedConnection> userConnections, PushMessage message) {
        if (userConnections == null || userConnections.isEmpty()) {
            return;
        }
        for (ManagedConnection entry : userConnections) {
            enqueue(entry, message);
        }
    }

    private void enqueue(ManagedConnection entry, PushMessage message) {
        synchronized (entry) {
            if (entry.released.get()) {
                return;
            }
            if (entry.pending.size() >= PER_CONNECTION_QUEUE_CAPACITY) {
                recordDrop(REASON_QUEUE_FULL);
                if (!entry.overflowWarned) {
                    // 每次积压只告警一次，丢弃总数看 chaos.push.dropped 指标，避免慢客户端刷屏
                    entry.overflowWarned = true;
                    LOGGER.warn("SSE connection queue is full (capacity={}), dropping push messages for a slow client",
                            PER_CONNECTION_QUEUE_CAPACITY);
                }
                return;
            }
            entry.pending.addLast(message);
        }
        scheduleDrain(entry);
    }

    private void sendHeartbeat() {
        long now = System.nanoTime();
        connections.forEach((key, userConnections) -> {
            for (ManagedConnection entry : userConnections) {
                if (isStalled(entry, now)) {
                    evictStalledConnection(entry);
                    continue;
                }
                synchronized (entry) {
                    if (entry.released.get() || entry.heartbeatPending) {
                        // 上一次心跳尚未写出时合并，不重复排队
                        continue;
                    }
                    entry.heartbeatPending = true;
                }
                scheduleDrain(entry);
            }
        });
        LOGGER.debug("SSE heartbeat scheduled for {} connection(s)", connectionCount());
    }

    private void scheduleDrain(ManagedConnection entry) {
        synchronized (entry) {
            if (entry.draining || entry.released.get()) {
                return;
            }
            entry.draining = true;
        }
        if (!submitDelivery(() -> drain(entry))) {
            int dropped;
            synchronized (entry) {
                entry.draining = false;
                dropped = entry.pending.size();
                entry.pending.clear();
                entry.heartbeatPending = false;
            }
            for (int i = 0; i < dropped; i++) {
                recordDrop(REASON_REJECTED);
            }
        }
    }

    /**
     * 单写者串行写出一个连接的待发消息；每批最多写 {@value #MAX_BATCH_PER_DRAIN} 条后让出线程以保证连接间公平。
     */
    private void drain(ManagedConnection entry) {
        int written = 0;
        while (true) {
            if (written >= MAX_BATCH_PER_DRAIN) {
                // 保持 draining 标记重新提交，单写者不变；关闭阶段或线程池已满无法提交时在当前线程继续排空
                if (submitDelivery(() -> drain(entry))) {
                    return;
                }
                written = 0;
            }
            written++;
            PushMessage next;
            boolean closeStalled = false;
            boolean released;
            synchronized (entry) {
                released = entry.released.get();
                if (released) {
                    entry.pending.clear();
                    entry.draining = false;
                    closeStalled = entry.stalled;
                    next = null;
                } else {
                    next = entry.pending.pollFirst();
                    if (entry.pending.isEmpty()) {
                        entry.overflowWarned = false;
                    }
                    if (next == null) {
                        if (!entry.heartbeatPending) {
                            entry.draining = false;
                            return;
                        }
                        entry.heartbeatPending = false;
                    }
                }
            }
            if (released) {
                if (closeStalled) {
                    // 心跳线程判定卡住与本线程写完之间的竞态：连接已被摘除但还没关闭，在这里关闭，
                    // 否则它不在登记表里、不再收心跳，客户端会一直挂到超时才重连
                    completeQuietly(entry);
                }
                return;
            }
            entry.writeStartedNanos = System.nanoTime();
            try {
                // SseEventBuilder 有状态且非线程安全，必须按连接、按写出时机单独构建
                entry.emitter.send(next == null ? SseEmitter.event().comment("heartbeat") : buildEvent(next));
            } catch (IOException | RuntimeException ex) {
                evictBrokenConnection(entry, ex);
                return;
            } finally {
                entry.writeStartedNanos = 0L;
            }
            if (entry.stalled) {
                // 卡住期间已被摘除：迟到的写出完成后关闭连接，让客户端重连而不是停在一个不再投递的连接上
                completeQuietly(entry);
                synchronized (entry) {
                    entry.pending.clear();
                    entry.draining = false;
                }
                return;
            }
        }
    }

    private boolean isStalled(ManagedConnection entry, long now) {
        long started = entry.writeStartedNanos;
        return started != 0L && now - started > stallThresholdNanos && !entry.released.get();
    }

    /**
     * 摘除写出卡住的连接：只释放槽位、停止投递，不调用 emitter 的完成方法——
     * 它与卡住的 send 共用同一把锁，在心跳线程上调用会把心跳一起卡住。卡住的写出结束或失败后由投递线程关闭连接。
     */
    private void evictStalledConnection(ManagedConnection entry) {
        entry.stalled = true;
        remove(entry.key, entry);
        int dropped;
        boolean writerActive;
        synchronized (entry) {
            dropped = entry.pending.size();
            entry.pending.clear();
            writerActive = entry.draining;
        }
        if (!writerActive) {
            // 判定卡住后写出恰好完成且投递线程已退出：没有线程会再关闭它，由这里关闭（此时没有进行中的 send，不会阻塞）
            completeQuietly(entry);
        }
        for (int i = 0; i < dropped; i++) {
            recordDrop(REASON_STALLED);
        }
        LOGGER.warn("SSE connection write stalled for more than {} ms, evicting it",
                TimeUnit.NANOSECONDS.toMillis(stallThresholdNanos));
    }

    private static void completeQuietly(ManagedConnection entry) {
        try {
            entry.emitter.complete();
        } catch (RuntimeException ignored) {
            // 连接可能已由客户端关闭
        }
    }

    private boolean submitDelivery(Runnable task) {
        if (deliveryExecutor.isShutdown()) {
            return false;
        }
        try {
            deliveryExecutor.execute(task);
            return true;
        } catch (RejectedExecutionException ex) {
            if (!deliveryExecutor.isShutdown()) {
                LOGGER.warn("SSE delivery executor rejected task: {}", ex.getMessage());
            }
            return false;
        }
    }

    private void recordDrop(String reason) {
        metrics.increment(ChaosMeterNames.PUSH_DROPPED, ChaosMeterNames.TAG_REASON, reason);
    }

    private static SseEmitter.SseEventBuilder buildEvent(PushMessage message) {
        SseEmitter.SseEventBuilder builder = SseEmitter.event()
                .name(message.event())
                .data(message.data(), MediaType.APPLICATION_JSON);
        if (message.id() != null && !message.id().isBlank()) {
            builder.id(message.id());
        }
        return builder;
    }

    private void evictBrokenConnection(ManagedConnection entry, Throwable cause) {
        remove(entry.key, entry);
        try {
            entry.emitter.completeWithError(cause);
        } catch (RuntimeException ignored) {
            // 底层连接已销毁时忽略重复关闭异常
        }
    }

    private void remove(String key, ManagedConnection entry) {
        connections.computeIfPresent(key, (ignored, userConnections) -> {
            userConnections.remove(entry);
            return userConnections.isEmpty() ? null : userConnections;
        });
        releaseSlot(entry);
    }

    private int closeAll(Deque<ManagedConnection> queue) {
        if (queue == null) {
            return 0;
        }
        int count = 0;
        ManagedConnection entry;
        while ((entry = queue.pollFirst()) != null) {
            if (closeConnection(entry)) {
                count++;
            }
        }
        return count;
    }

    private boolean closeConnection(ManagedConnection entry) {
        boolean firstRelease = releaseSlot(entry);
        try {
            entry.emitter.complete();
        } catch (RuntimeException ignored) {
            // 连接可能已由客户端关闭
        }
        return firstRelease;
    }

    private boolean tryReserveGlobalSlot() {
        while (true) {
            int current = activeConnections.get();
            if (current >= maxTotalConnections) {
                return false;
            }
            if (activeConnections.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private boolean releaseSlot(ManagedConnection entry) {
        if (entry.released.compareAndSet(false, true)) {
            byEmitter.remove(entry.emitter, entry);
            activeConnections.updateAndGet(val -> Math.max(0, val - 1));
            return true;
        }
        return false;
    }

    private static String key(String tenantId, String userId) {
        return (tenantId == null ? "" : tenantId) + "\u0000" + userId;
    }

    /**
     * 单个连接及其串行投递状态；待发队列、心跳标记、投递中标记与积压告警标记均由实例锁保护。
     */
    private static final class ManagedConnection {

        private final String key;

        private final SseEmitter emitter;

        private final AtomicBoolean released = new AtomicBoolean(false);

        private final Deque<PushMessage> pending = new ArrayDeque<>();

        private boolean heartbeatPending;

        private boolean draining;

        private boolean overflowWarned;

        /**
         * 当前写出开始的 {@link System#nanoTime()}，空闲时为 0。
         */
        private volatile long writeStartedNanos;

        /**
         * 因写出卡住被摘除。
         */
        private volatile boolean stalled;

        private ManagedConnection(String key, SseEmitter emitter) {
            this.key = key;
            this.emitter = emitter;
        }
    }
}
