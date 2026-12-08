package com.chaos.web.push;

import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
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
 * <p>具备三道保护：</p>
 * <ul>
 *     <li>单用户最多保留 {@code maxConnectionsPerUser} 个连接（多个浏览器标签页），超过时关闭最早的连接；</li>
 *     <li>单实例全局连接上限 {@code maxTotalConnections}（默认 {@value #DEFAULT_MAX_TOTAL_CONNECTIONS}），超出时以 429 拒绝；</li>
 *     <li>心跳与消息发送均提交至有界异步线程池执行，单连接写出异常或慢客户端立即摘除，避免阻塞心跳调度器或 Redis 监听线程。</li>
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

    private static final int DELIVERY_QUEUE_CAPACITY = 4_096;

    private static final Logger LOGGER = LoggerFactory.getLogger(SseConnectionRegistry.class);

    private final Map<String, Deque<ManagedConnection>> connections = new ConcurrentHashMap<>();

    private final AtomicInteger activeConnections = new AtomicInteger();

    private final Duration connectionTimeout;

    private final int maxConnectionsPerUser;

    private final int maxTotalConnections;

    private final ScheduledExecutorService heartbeat;

    private final ExecutorService deliveryExecutor;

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
        Objects.requireNonNull(pushRelay, "pushRelay must not be null");
        this.connectionTimeout = Objects.requireNonNull(connectionTimeout, "connectionTimeout must not be null");
        Objects.requireNonNull(heartbeatInterval, "heartbeatInterval must not be null");
        this.maxConnectionsPerUser = Math.max(maxConnectionsPerUser, 1);
        this.maxTotalConnections = Math.max(maxTotalConnections, 1);
        int workers = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        int queueCapacity = Math.max(DELIVERY_QUEUE_CAPACITY, this.maxTotalConnections);
        AtomicInteger workerSeq = new AtomicInteger();
        this.deliveryExecutor = new ThreadPoolExecutor(
                workers,
                workers * 2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                runnable -> {
                    Thread thread = new Thread(runnable, "chaos-sse-delivery-" + workerSeq.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                (task, executor) -> LOGGER.warn("SSE delivery queue is full (capacity={}), dropping push task",
                        queueCapacity));
        this.heartbeat = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "chaos-sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        long interval = Math.max(1L, heartbeatInterval.toMillis());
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
        ManagedConnection entry = new ManagedConnection(emitter, new AtomicBoolean(false));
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
     * @param emitter 目标连接
     * @param messages 待补发消息列表
     */
    public void replay(SseEmitter emitter, List<PushMessage> messages) {
        if (emitter == null || messages == null || messages.isEmpty()) {
            return;
        }
        List<PushMessage> copy = List.copyOf(messages);
        submitDelivery(() -> {
            for (PushMessage message : copy) {
                if (message == null) {
                    continue;
                }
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
            sendAsync(targetKey, connections.get(targetKey), message);
            return;
        }
        String tenantPrefix = message.tenantId() + "\u0000";
        connections.forEach((entryKey, userConnections) -> {
            if (entryKey.startsWith(tenantPrefix)) {
                sendAsync(entryKey, userConnections, message);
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
        activeConnections.set(0);
    }

    private void sendAsync(String key, Deque<ManagedConnection> userConnections, PushMessage message) {
        if (userConnections == null || userConnections.isEmpty()) {
            return;
        }
        for (ManagedConnection entry : userConnections) {
            submitDelivery(() -> {
                if (entry.released().get()) {
                    return;
                }
                try {
                    entry.emitter().send(buildEvent(message));
                } catch (IOException | RuntimeException ex) {
                    evictBrokenConnection(key, entry, ex);
                }
            });
        }
    }

    private void sendHeartbeat() {
        connections.forEach((key, userConnections) -> {
            for (ManagedConnection entry : userConnections) {
                submitDelivery(() -> {
                    if (entry.released().get()) {
                        return;
                    }
                    try {
                        entry.emitter().send(SseEmitter.event().comment("heartbeat"));
                    } catch (IOException | RuntimeException ex) {
                        evictBrokenConnection(key, entry, ex);
                    }
                });
            }
        });
        LOGGER.debug("SSE heartbeat scheduled for {} connection(s)", connectionCount());
    }

    private void submitDelivery(Runnable task) {
        if (deliveryExecutor.isShutdown()) {
            return;
        }
        try {
            deliveryExecutor.execute(task);
        } catch (RuntimeException ex) {
            LOGGER.debug("Skipped SSE delivery task on shutdown: {}", ex.getMessage());
        }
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

    private void evictBrokenConnection(String key, ManagedConnection entry, Throwable cause) {
        remove(key, entry);
        try {
            entry.emitter().completeWithError(cause);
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
            entry.emitter().complete();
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
        if (entry.released().compareAndSet(false, true)) {
            activeConnections.updateAndGet(val -> Math.max(0, val - 1));
            return true;
        }
        return false;
    }

    private static String key(String tenantId, String userId) {
        return (tenantId == null ? "" : tenantId) + "\u0000" + userId;
    }

    private record ManagedConnection(SseEmitter emitter, AtomicBoolean released) {
    }
}
