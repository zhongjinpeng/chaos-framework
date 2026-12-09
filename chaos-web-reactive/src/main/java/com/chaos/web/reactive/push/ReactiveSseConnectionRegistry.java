package com.chaos.web.reactive.push;

import com.chaos.core.exception.ChaosException;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/**
 * 本实例上的 WebFlux SSE 连接登记表，连接规则与 Servlet 的 {@code SseConnectionRegistry} 一致。
 *
 * <ul>
 *     <li>单用户超过连接上限时关闭最早的连接，单实例超过总上限时以 429 拒绝；</li>
 *     <li>每个连接一个有界缓冲（{@value #BUFFER_SIZE} 条）的单播 Sink，同一连接的消息严格按入队顺序写出；
 *     重连补发的消息先于建连后到达的实时消息写出，且不占用缓冲容量；</li>
 *     <li>慢客户端缓冲写满时丢弃新消息（连接保留，不影响其他连接），计入 {@link ChaosMeterNames#PUSH_DROPPED}，
 *     标签 {@link ChaosMeterNames#TAG_REASON}={@code queue-full}，每次积压只告警一次；</li>
 *     <li>心跳按连接合并：客户端读取跟不上时一个连接最多挂起一次心跳，不在连接上堆积；</li>
 *     <li>连接在订阅时登记，完成、出错、超时或客户端断开（取消）时释放槽位。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveSseConnectionRegistry implements AutoCloseable {

    static final int BUFFER_SIZE = 256;

    private static final String REASON_QUEUE_FULL = "queue-full";

    private static final Logger log = LoggerFactory.getLogger(ReactiveSseConnectionRegistry.class);

    private final Map<ConnectionKey, Deque<Connection>> connections = new ConcurrentHashMap<>();

    private final AtomicInteger activeConnections = new AtomicInteger();

    private final Duration connectionTimeout;

    private final Duration heartbeatInterval;

    private final int maxConnectionsPerUser;

    private final int maxTotalConnections;

    private final ChaosMetrics metrics;

    private volatile boolean closed;

    /**
     * 创建登记表并订阅推送转发。
     *
     * @param pushRelay 推送转发
     * @param connectionTimeout 单个连接的最长时长，到期后由客户端自动重连
     * @param heartbeatInterval 心跳间隔，应小于代理的空闲超时
     * @param maxConnectionsPerUser 同一用户的最大连接数
     * @param maxTotalConnections 本实例最大连接数
     */
    public ReactiveSseConnectionRegistry(PushRelay pushRelay, Duration connectionTimeout, Duration heartbeatInterval,
            int maxConnectionsPerUser, int maxTotalConnections) {
        this(pushRelay, connectionTimeout, heartbeatInterval, maxConnectionsPerUser, maxTotalConnections, null);
    }

    /**
     * 创建带丢弃计数的登记表并订阅推送转发。
     *
     * @param pushRelay 推送转发
     * @param connectionTimeout 单个连接的最长时长，到期后由客户端自动重连
     * @param heartbeatInterval 心跳间隔，应小于代理的空闲超时
     * @param maxConnectionsPerUser 同一用户的最大连接数
     * @param maxTotalConnections 本实例最大连接数
     * @param metrics 治理指标端口，为 {@code null} 时不上报
     */
    public ReactiveSseConnectionRegistry(PushRelay pushRelay, Duration connectionTimeout, Duration heartbeatInterval,
            int maxConnectionsPerUser, int maxTotalConnections, ChaosMetrics metrics) {
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.connectionTimeout = Objects.requireNonNull(connectionTimeout, "connectionTimeout must not be null");
        this.heartbeatInterval = Objects.requireNonNull(heartbeatInterval, "heartbeatInterval must not be null");
        this.maxConnectionsPerUser = Math.max(maxConnectionsPerUser, 1);
        this.maxTotalConnections = Math.max(maxTotalConnections, 1);
        Objects.requireNonNull(pushRelay, "pushRelay must not be null").subscribe(this::deliver);
    }

    /**
     * 建立连接，订阅时登记。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param missed 重连后先补发的消息；补发期间到达的新消息排在其后
     * @return 事件流；超过总连接上限时为 {@link ChaosException} 错误信号
     */
    public Flux<ServerSentEvent<String>> connect(String tenantId, String userId, Flux<PushMessage> missed) {
        Objects.requireNonNull(userId, "userId must not be null");
        ConnectionKey key = new ConnectionKey(tenantId == null ? "" : tenantId, userId);
        Flux<PushMessage> replayed = missed == null ? Flux.empty() : missed;
        return Flux.defer(() -> {
            Connection connection = register(key);
            try {
                // 首个注释事件让响应头立即发出，否则浏览器在第一条消息前一直处于连接中
                Flux<ServerSentEvent<String>> events = Flux.concat(
                        Flux.just(comment("connected")),
                        replayed.map(ReactiveSseConnectionRegistry::toEvent),
                        connection.messages.asFlux()
                                .doOnNext(ignored -> connection.onDelivered())
                                .map(ReactiveSseConnectionRegistry::toEvent));
                Flux<ServerSentEvent<String>> heartbeat = Flux.interval(heartbeatInterval)
                        .onBackpressureDrop()
                        .map(tick -> comment("heartbeat"));
                // 预取 1：客户端读取跟不上时每个来源最多挂起一个元素，心跳由 onBackpressureDrop 合并而不堆积
                return Flux.merge(1, events, heartbeat)
                        .takeUntilOther(connection.termination.asMono())
                        .take(connectionTimeout)
                        .doFinally(signal -> remove(key, connection));
            } catch (RuntimeException | Error ex) {
                // 组装事件流失败时登记已完成但 doFinally 尚未挂上，必须显式释放槽位
                remove(key, connection);
                throw ex;
            }
        });
    }

    /**
     * 本实例是否已达到连接上限。
     *
     * @return 达到上限时返回 {@code true}
     */
    public boolean isFull() {
        return closed || activeConnections.get() >= maxTotalConnections;
    }

    /**
     * 本实例当前连接数。
     *
     * @return 连接数
     */
    public int connectionCount() {
        return activeConnections.get();
    }

    /**
     * 断开指定用户的全部连接，用于封禁或强制下线。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识
     * @return 断开的连接数
     */
    public int disconnectUser(String tenantId, String userId) {
        return terminate(new ConnectionKey(tenantId == null ? "" : tenantId, userId));
    }

    /**
     * 断开指定租户的全部连接，用于租户冻结或停用。
     *
     * @param tenantId 租户标识
     * @return 断开的连接数
     */
    public int disconnectTenant(String tenantId) {
        String tenant = tenantId == null ? "" : tenantId;
        return connections.keySet().stream().filter(key -> key.tenantId().equals(tenant))
                .mapToInt(this::terminate).sum();
    }

    /**
     * 拒绝新连接并结束全部现有连接。
     */
    @Override
    public void close() {
        closed = true;
        connections.keySet().forEach(this::terminate);
    }

    private void deliver(PushMessage message) {
        if (message == null) {
            return;
        }
        if (message.userId() != null) {
            snapshot(new ConnectionKey(message.tenantId(), message.userId()))
                    .forEach(connection -> connection.emit(message));
            return;
        }
        connections.keySet().stream().filter(key -> key.tenantId().equals(message.tenantId()))
                .forEach(key -> snapshot(key).forEach(connection -> connection.emit(message)));
    }

    private Connection register(ConnectionKey key) {
        Connection connection = new Connection(metrics);
        List<Connection> evicted = new ArrayList<>();
        connections.compute(key, (ignored, existing) -> {
            Deque<Connection> queue = existing == null ? new ArrayDeque<>() : existing;
            while (queue.size() >= maxConnectionsPerUser) {
                Connection oldest = queue.pollFirst();
                release(oldest);
                evicted.add(oldest);
            }
            if (reserve()) {
                connection.reserved.set(true);
                queue.addLast(connection);
            }
            return queue.isEmpty() ? null : queue;
        });
        evicted.forEach(Connection::terminate);
        if (!connection.reserved.get()) {
            throw new ChaosException(CommonErrorCode.TOO_MANY_REQUESTS, "SSE connection limit exceeded");
        }
        if (closed) {
            // 与 close() 并发时补充终止，避免停机后遗留连接
            connection.terminate();
        }
        return connection;
    }

    private boolean reserve() {
        int previous = activeConnections.getAndUpdate(count -> count < maxTotalConnections ? count + 1 : count);
        return previous < maxTotalConnections;
    }

    private void remove(ConnectionKey key, Connection connection) {
        connections.computeIfPresent(key, (ignored, queue) -> {
            queue.remove(connection);
            return queue.isEmpty() ? null : queue;
        });
        release(connection);
    }

    private void release(Connection connection) {
        if (connection.reserved.compareAndSet(true, false)) {
            activeConnections.decrementAndGet();
        }
    }

    private int terminate(ConnectionKey key) {
        List<Connection> current = snapshot(key);
        current.forEach(Connection::terminate);
        return current.size();
    }

    private List<Connection> snapshot(ConnectionKey key) {
        List<Connection> copy = new ArrayList<>();
        connections.computeIfPresent(key, (ignored, queue) -> {
            copy.addAll(queue);
            return queue;
        });
        return copy;
    }

    private static ServerSentEvent<String> comment(String text) {
        return ServerSentEvent.<String>builder().comment(text).build();
    }

    private static ServerSentEvent<String> toEvent(PushMessage message) {
        ServerSentEvent.Builder<String> builder =
                ServerSentEvent.<String>builder().event(message.event()).data(message.data());
        return message.id() == null ? builder.build() : builder.id(message.id()).build();
    }

    private record ConnectionKey(String tenantId, String userId) {
    }

    private static final class Connection {

        private final ArrayBlockingQueue<PushMessage> buffer = new ArrayBlockingQueue<>(BUFFER_SIZE);

        private final Sinks.Many<PushMessage> messages = Sinks.many().unicast().onBackpressureBuffer(buffer);

        private final Sinks.Empty<Void> termination = Sinks.empty();

        private final AtomicBoolean reserved = new AtomicBoolean();

        /**
         * 本次积压是否已告警；缓冲被读空后复位，避免慢客户端刷屏。
         */
        private final AtomicBoolean overflowWarned = new AtomicBoolean();

        private final ChaosMetrics metrics;

        private Connection(ChaosMetrics metrics) {
            this.metrics = metrics;
        }

        /**
         * 推送可能来自多个线程，Sink 要求串行发送；缓冲已满时丢弃本条消息并计数，连接保留。
         */
        private void emit(PushMessage message) {
            Sinks.EmitResult result;
            synchronized (this) {
                result = messages.tryEmitNext(message);
            }
            if (result == Sinks.EmitResult.FAIL_OVERFLOW) {
                metrics.increment(ChaosMeterNames.PUSH_DROPPED, ChaosMeterNames.TAG_REASON, REASON_QUEUE_FULL);
                if (overflowWarned.compareAndSet(false, true)) {
                    log.warn("SSE connection buffer is full (capacity={}), dropping push messages for a slow client",
                            BUFFER_SIZE);
                }
            }
        }

        private void onDelivered() {
            if (buffer.isEmpty()) {
                overflowWarned.set(false);
            }
        }

        private void terminate() {
            termination.tryEmitEmpty();
        }
    }
}
