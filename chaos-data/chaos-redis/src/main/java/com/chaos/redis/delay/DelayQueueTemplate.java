package com.chaos.redis.delay;

import com.chaos.redis.key.RedisKeyPrefix;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.redisson.api.RDelayedQueue;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.ByteArrayCodec;
import org.redisson.client.codec.Codec;
import org.redisson.client.handler.State;
import org.redisson.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

/**
 * 基于 Redis 有序集合 + Lua 脚本的延迟队列模板，支持至少一次（at-least-once）消费。
 *
 * <p>每个队列使用四个同 slot 的 key：{@code {prefix}chaos:delay:{队列名}:due}（到期时间有序集合）、
 * {@code ...:processing}（处理中有序集合，分值为可见性截止时间）、{@code ...:payloads}（消息内容）和
 * {@code ...:attempts}（投递次数）。到期判断使用 Redis 服务端 {@code TIME}，不依赖任何实例的后台转移任务，
 * 因此只做消费、从未 {@link #offer} 的实例同样能取到到期元素。</p>
 *
 * <p>消费语义：</p>
 * <ul>
 *     <li>{@link #poll(String, Duration)} / {@link #take(String, Duration)}：取出后消息进入处理中，处理成功调用
 *     {@link #ack(DelayedMessage)}；进程在确认前崩溃时，可见性超时后消息会被任意实例的下一次取出操作重新投递
 *     （至少一次，业务需要幂等）。需要稍后重试可调用 {@link #retry(DelayedMessage, Duration)}。</li>
 *     <li>{@link #take(String)}：兼容旧 API，取出即删除（至多一次），崩溃会丢失正在处理的元素。</li>
 * </ul>
 *
 * <p>内容无法解码的消息（类被删除、编解码器变更）移入死信（{@code ...:dead}、{@code ...:dead-payloads}、
 * {@code ...:dead-reasons}）并记录 ERROR 日志，不影响后续消息；业务也可调用
 * {@link #deadLetter(DelayedMessage, String)} 主动移入。死信不会自动过期，用 {@link #deadLetters(String, int, int)} 查询、
 * {@link #replayDeadLetter(String, String, Duration)} 重放。</p>
 *
 * <p>阻塞式 {@code take} 通过轮询实现：队列为空或下一个元素未到期时，最多休眠 {@code pollInterval}
 * 后重试。</p>
 *
 * <p>兼容性：旧版本基于 Redisson {@code RDelayedQueue}，数据存放在 {@code {prefix}{队列名}} 列表和 Redisson
 * 内部 key 中。首次读取某个队列时若发现旧数据，会临时启用 {@code RDelayedQueue} 转移旧的未到期元素，并优先
 * 消费旧就绪列表（取出即删除），旧数据清空后自动停止。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@SuppressWarnings("deprecation")
public class DelayQueueTemplate implements DisposableBean {

    /**
     * 默认轮询间隔。
     */
    public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofMillis(200);

    static final long LEGACY_RECHECK_MILLIS = 60_000L;

    static final String OFFER_SCRIPT = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            redis.call('HSET', KEYS[2], ARGV[1], ARGV[2])
            redis.call('ZADD', KEYS[1], now + tonumber(ARGV[3]), ARGV[1])
            return 1
            """;

    static final String RESERVE_SCRIPT = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            local expired = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', now, 'WITHSCORES', 'LIMIT', 0, 100)
            for i = 1, #expired, 2 do
                redis.call('ZREM', KEYS[2], expired[i])
                redis.call('ZADD', KEYS[1], expired[i + 1], expired[i])
            end
            local due = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', now, 'LIMIT', 0, 1)
            if #due == 0 then
                local nextDue = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
                if #nextDue == 0 then
                    return {}
                end
                return {'', '', tostring(tonumber(nextDue[2]) - now)}
            end
            local id = due[1]
            redis.call('ZREM', KEYS[1], id)
            local payload = redis.call('HGET', KEYS[3], id)
            if not payload then
                redis.call('HDEL', KEYS[4], id)
                return {'', '', '0'}
            end
            local attempt = redis.call('HINCRBY', KEYS[4], id, 1)
            local visibility = tonumber(ARGV[1])
            if visibility > 0 then
                redis.call('ZADD', KEYS[2], now + visibility, id)
            else
                redis.call('HDEL', KEYS[3], id)
                redis.call('HDEL', KEYS[4], id)
            end
            return {id, payload, tostring(attempt)}
            """;

    static final String ACK_SCRIPT = """
            if redis.call('HGET', KEYS[4], ARGV[1]) ~= ARGV[2] then
                return 0
            end
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('HDEL', KEYS[3], ARGV[1])
            redis.call('HDEL', KEYS[4], ARGV[1])
            return 1
            """;

    static final String RETRY_SCRIPT = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            if redis.call('HGET', KEYS[4], ARGV[1]) ~= ARGV[2] then
                return 0
            end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('ZADD', KEYS[1], now + tonumber(ARGV[3]), ARGV[1])
            return 1
            """;

    static final String DEAD_LETTER_SCRIPT = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            if ARGV[5] == '1' and redis.call('HGET', KEYS[4], ARGV[1]) ~= ARGV[2] then
                return 0
            end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('HDEL', KEYS[3], ARGV[1])
            redis.call('HDEL', KEYS[4], ARGV[1])
            redis.call('ZADD', KEYS[5], now, ARGV[1])
            redis.call('HSET', KEYS[6], ARGV[1], ARGV[3])
            redis.call('HSET', KEYS[7], ARGV[1], ARGV[4])
            return 1
            """;

    static final String DEAD_LETTER_LIST_SCRIPT = """
            local ids = redis.call('ZRANGE', KEYS[5], ARGV[1], ARGV[2], 'WITHSCORES')
            local result = {}
            for i = 1, #ids, 2 do
                result[#result + 1] = ids[i]
                result[#result + 1] = ids[i + 1]
                result[#result + 1] = redis.call('HGET', KEYS[7], ids[i]) or ''
            end
            return result
            """;

    static final String DEAD_LETTER_REPLAY_SCRIPT = """
            if redis.replicate_commands then pcall(redis.replicate_commands) end
            local payload = redis.call('HGET', KEYS[6], ARGV[1])
            if not payload then
                return 0
            end
            local t = redis.call('TIME')
            local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
            redis.call('HSET', KEYS[3], ARGV[1], payload)
            redis.call('ZADD', KEYS[1], now + tonumber(ARGV[2]), ARGV[1])
            redis.call('ZREM', KEYS[5], ARGV[1])
            redis.call('HDEL', KEYS[6], ARGV[1])
            redis.call('HDEL', KEYS[7], ARGV[1])
            return 1
            """;

    static final String DEAD_LETTER_DELETE_SCRIPT = """
            local removed = redis.call('ZREM', KEYS[5], ARGV[1])
            redis.call('HDEL', KEYS[6], ARGV[1])
            redis.call('HDEL', KEYS[7], ARGV[1])
            return removed
            """;

    private static final Logger log = LoggerFactory.getLogger(DelayQueueTemplate.class);

    private static final int MAX_REASON_LENGTH = 1024;

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final Codec explicitCodec;

    private final long pollIntervalMillis;

    private final Map<String, RDelayedQueue<?>> legacyQueues = new ConcurrentHashMap<>();

    private final Map<String, Long> legacyCheckedAt = new ConcurrentHashMap<>();

    /**
     * 创建不带 key 前缀的延迟队列模板。
     */
    public DelayQueueTemplate(RedissonClient redissonClient) {
        this(redissonClient, RedisKeyPrefix.none());
    }

    /**
     * 创建带 key 前缀的延迟队列模板，消息使用 Redisson 客户端配置的编解码器。
     */
    public DelayQueueTemplate(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this(redissonClient, keyPrefix, null, DEFAULT_POLL_INTERVAL);
    }

    /**
     * 创建延迟队列模板。
     *
     * @param redissonClient Redisson 客户端
     * @param keyPrefix key 前缀
     * @param codec 消息编解码器；为 {@code null} 时使用 Redisson 客户端配置的编解码器
     * @param pollInterval 阻塞取出时的最大轮询间隔，必须为正
     */
    public DelayQueueTemplate(RedissonClient redissonClient, RedisKeyPrefix keyPrefix, Codec codec, Duration pollInterval) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
        this.explicitCodec = codec;
        if (pollInterval == null || pollInterval.isNegative() || pollInterval.isZero()) {
            throw new IllegalArgumentException("pollInterval must be positive");
        }
        this.pollIntervalMillis = pollInterval.toMillis();
    }

    /**
     * 投递延迟元素。同一个值可以重复投递，每次投递都是独立的消息。
     *
     * @param delay 延迟时间，不能为 {@code null} 或负数
     */
    public <T> void offer(String queueName, T value, Duration delay) {
        if (delay == null || delay.isNegative()) {
            throw new IllegalArgumentException("delay must not be null or negative");
        }
        Objects.requireNonNull(value, "value must not be null");
        QueueKeys keys = keys(queueName);
        script().eval(keys.due(), RScript.Mode.READ_WRITE, OFFER_SCRIPT, RScript.ReturnType.LONG,
                List.of(keys.due(), keys.payloads()),
                utf8(UUID.randomUUID().toString()), encode(value), utf8(Long.toString(delay.toMillis())));
    }

    /**
     * 阻塞获取到期元素，取出即删除（至多一次）。
     *
     * <p>处理过程中进程崩溃会丢失该元素；需要至少一次语义请使用 {@link #take(String, Duration)} +
     * {@link #ack(DelayedMessage)}。</p>
     */
    public <T> T take(String queueName) throws InterruptedException {
        return this.<T>take(queueName, Duration.ZERO).value();
    }

    /**
     * 阻塞获取到期元素，元素进入处理中状态，直到 {@link #ack(DelayedMessage)} 或可见性超时后重新投递。
     *
     * @param visibilityTimeout 可见性超时；为零时取出即删除
     */
    public <T> DelayedMessage<T> take(String queueName, Duration visibilityTimeout) throws InterruptedException {
        while (true) {
            if (Thread.interrupted()) {
                throw new InterruptedException("delay queue take interrupted");
            }
            Reservation<T> reservation = reserve(queueName, visibilityTimeout);
            if (reservation.message() != null) {
                return reservation.message();
            }
            long wait = reservation.nextDueMillis() < 0
                    ? pollIntervalMillis
                    : Math.max(1L, Math.min(pollIntervalMillis, reservation.nextDueMillis()));
            Thread.sleep(wait);
        }
    }

    /**
     * 非阻塞获取一个到期元素，语义同 {@link #take(String, Duration)}。
     *
     * @param visibilityTimeout 可见性超时；为零时取出即删除
     * @return 没有到期元素时为空
     */
    public <T> Optional<DelayedMessage<T>> poll(String queueName, Duration visibilityTimeout) {
        while (true) {
            Reservation<T> reservation = reserve(queueName, visibilityTimeout);
            if (reservation.message() != null) {
                return Optional.of(reservation.message());
            }
            if (reservation.nextDueMillis() != 0) {
                return Optional.empty();
            }
        }
    }

    /**
     * 确认消息处理成功并删除。
     *
     * @return {@code false} 表示消息已因可见性超时被其他消费者重新取出（或已被确认），本次确认无效
     */
    public boolean ack(DelayedMessage<?> message) {
        Objects.requireNonNull(message, "message must not be null");
        if (message.legacy()) {
            return true;
        }
        QueueKeys keys = keys(message.queueName());
        Long result = script().eval(keys.due(), RScript.Mode.READ_WRITE, ACK_SCRIPT, RScript.ReturnType.LONG,
                keys.all(), utf8(message.id()), utf8(Integer.toString(message.deliveryCount())));
        return result != null && result == 1L;
    }

    /**
     * 放回队列，在 {@code delay} 之后重新投递（投递次数继续累加）。
     *
     * @return {@code false} 表示消息已被其他消费者重新取出或已确认
     */
    public boolean retry(DelayedMessage<?> message, Duration delay) {
        Objects.requireNonNull(message, "message must not be null");
        if (delay == null || delay.isNegative()) {
            throw new IllegalArgumentException("delay must not be null or negative");
        }
        if (message.legacy()) {
            offer(message.queueName(), message.value(), delay);
            return true;
        }
        QueueKeys keys = keys(message.queueName());
        Long result = script().eval(keys.due(), RScript.Mode.READ_WRITE, RETRY_SCRIPT, RScript.ReturnType.LONG,
                keys.all(), utf8(message.id()), utf8(Integer.toString(message.deliveryCount())),
                utf8(Long.toString(delay.toMillis())));
        return result != null && result == 1L;
    }

    /**
     * 把无法处理的消息移入死信，不再重新投递；用于业务判断消息永远不可能成功，或投递次数超过上限。
     *
     * @param message 取出的消息
     * @param reason 原因，超过 1024 字符会截断
     * @return {@code false} 表示消息已被其他消费者重新取出或已确认，本次操作无效
     * @throws IllegalArgumentException 消息来自升级前的旧队列（取出即删除，没有消息 ID）
     * @since 4.4.0
     */
    public boolean deadLetter(DelayedMessage<?> message, String reason) {
        Objects.requireNonNull(message, "message must not be null");
        if (message.legacy()) {
            throw new IllegalArgumentException("legacy delay queue message cannot be dead-lettered");
        }
        return moveToDeadLetter(keys(message.queueName()), message.id(), message.deliveryCount(),
                encode(message.value()), reason, true);
    }

    /**
     * 按进入死信的时间升序查询死信。
     *
     * @param queueName 队列名
     * @param offset 跳过条数
     * @param limit 最大返回条数
     * @return 死信列表，不含消息内容（可能无法解码）
     * @since 4.4.0
     */
    public List<DelayQueueDeadLetter> deadLetters(String queueName, int offset, int limit) {
        if (offset < 0 || limit < 1) {
            throw new IllegalArgumentException("offset must not be negative and limit must be positive");
        }
        QueueKeys keys = keys(queueName);
        List<Object> rows = script().eval(keys.due(), RScript.Mode.READ_ONLY, DEAD_LETTER_LIST_SCRIPT,
                RScript.ReturnType.LIST, keys.withDeadLetters(), utf8(Integer.toString(offset)),
                utf8(Long.toString((long) offset + limit - 1)));
        List<DelayQueueDeadLetter> result = new ArrayList<>();
        for (int i = 0; rows != null && i + 2 < rows.size(); i += 3) {
            result.add(new DelayQueueDeadLetter(queueName, text(rows.get(i)),
                    Instant.ofEpochMilli((long) Double.parseDouble(text(rows.get(i + 1)))), text(rows.get(i + 2))));
        }
        return List.copyOf(result);
    }

    /**
     * 把死信放回队列，投递次数重新计算；通常在修复消费代码或补齐消息类之后调用。
     *
     * @param queueName 队列名
     * @param id 死信消息 ID
     * @param delay 重新投递前的延迟
     * @return 死信不存在时返回 {@code false}
     * @since 4.4.0
     */
    public boolean replayDeadLetter(String queueName, String id, Duration delay) {
        requireId(id);
        if (delay == null || delay.isNegative()) {
            throw new IllegalArgumentException("delay must not be null or negative");
        }
        QueueKeys keys = keys(queueName);
        Long result = script().eval(keys.due(), RScript.Mode.READ_WRITE, DEAD_LETTER_REPLAY_SCRIPT,
                RScript.ReturnType.LONG, keys.withDeadLetters(), utf8(id), utf8(Long.toString(delay.toMillis())));
        return result != null && result == 1L;
    }

    /**
     * 永久删除一条死信。
     *
     * @return 死信不存在时返回 {@code false}
     * @since 4.4.0
     */
    public boolean deleteDeadLetter(String queueName, String id) {
        requireId(id);
        QueueKeys keys = keys(queueName);
        Long result = script().eval(keys.due(), RScript.Mode.READ_WRITE, DEAD_LETTER_DELETE_SCRIPT,
                RScript.ReturnType.LONG, keys.withDeadLetters(), utf8(id));
        return result != null && result == 1L;
    }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
    }

    @Override
    public void destroy() {
        legacyQueues.values().forEach(RDelayedQueue::destroy);
        legacyQueues.clear();
        legacyCheckedAt.clear();
    }

    private <T> Reservation<T> reserve(String queueName, Duration visibilityTimeout) {
        if (visibilityTimeout == null || visibilityTimeout.isNegative()) {
            throw new IllegalArgumentException("visibilityTimeout must not be null or negative");
        }
        Optional<DelayedMessage<T>> legacy = pollLegacy(queueName);
        if (legacy.isPresent()) {
            return new Reservation<>(legacy.get(), 0L);
        }
        QueueKeys keys = keys(queueName);
        // 先确认编解码器可用再取消息：配置错误不应把正常消息送进死信。
        Codec codec = codec();
        List<Object> result = script().eval(keys.due(), RScript.Mode.READ_WRITE, RESERVE_SCRIPT,
                RScript.ReturnType.LIST, keys.all(), utf8(Long.toString(visibilityTimeout.toMillis())));
        if (result == null || result.isEmpty()) {
            return new Reservation<>(null, -1L);
        }
        String id = text(result.get(0));
        long third = Long.parseLong(text(result.get(2)));
        if (id.isEmpty()) {
            return new Reservation<>(null, Math.max(0L, third));
        }
        byte[] payload = bytes(result.get(1));
        T value;
        try {
            value = decode(codec, payload);
        } catch (IOException | RuntimeException ex) {
            // 不隔离的话：取出即删除模式会丢消息，至少一次模式会每次可见性超时后重复失败。
            String reason = "undecodable payload: " + ex;
            moveToDeadLetter(keys, id, (int) third, payload, reason, !visibilityTimeout.isZero());
            log.error("Delay queue payload cannot be decoded, moved to dead letters, queue={}, id={}, attempt={}",
                    queueName, id, third, ex);
            return new Reservation<>(null, 0L);
        }
        return new Reservation<>(new DelayedMessage<>(queueName, id, value, (int) third), 0L);
    }

    /**
     * 兼容升级前基于 {@code RDelayedQueue} 的数据：存在旧数据时转移并优先消费。
     *
     * <p>没有旧数据时每 {@link #LEGACY_RECHECK_MILLIS} 毫秒才重新检查一次，覆盖滚动升级期间旧实例继续投递的情况。</p>
     */
    @SuppressWarnings("unchecked")
    private <T> Optional<DelayedMessage<T>> pollLegacy(String queueName) {
        String base = keyPrefix.apply(queueName);
        if (!legacyQueues.containsKey(queueName)) {
            long now = System.currentTimeMillis();
            Long checkedAt = legacyCheckedAt.get(queueName);
            if (checkedAt != null && now - checkedAt < LEGACY_RECHECK_MILLIS) {
                return Optional.empty();
            }
            legacyCheckedAt.put(queueName, now);
            if (!legacyExists(base)) {
                return Optional.empty();
            }
            legacyQueues.computeIfAbsent(queueName,
                    name -> redissonClient.getDelayedQueue(redissonClient.getBlockingQueue(base)));
        }
        T value = (T) redissonClient.getQueue(base).poll();
        if (value != null) {
            return Optional.of(new DelayedMessage<>(queueName, null, value, 1));
        }
        if (!legacyExists(base)) {
            RDelayedQueue<?> legacyQueue = legacyQueues.remove(queueName);
            if (legacyQueue != null) {
                legacyQueue.destroy();
            }
        }
        return Optional.empty();
    }

    private boolean legacyExists(String base) {
        return redissonClient.getKeys().countExists(base, "redisson_delay_queue_timeout:{" + base + "}") > 0;
    }

    private RScript script() {
        return redissonClient.getScript(ByteArrayCodec.INSTANCE);
    }

    private QueueKeys keys(String queueName) {
        if (queueName == null || queueName.isBlank()) {
            throw new IllegalArgumentException("queueName must not be blank");
        }
        String base = keyPrefix.apply("chaos:delay:{" + queueName + "}:");
        return new QueueKeys(base + "due", base + "processing", base + "payloads", base + "attempts");
    }

    private Codec codec() {
        if (explicitCodec != null) {
            return explicitCodec;
        }
        Config config = redissonClient.getConfig();
        Codec codec = config == null ? null : config.getCodec();
        if (codec == null) {
            throw new IllegalStateException("Redisson codec is not configured");
        }
        return codec;
    }

    private byte[] encode(Object value) {
        ByteBuf buf = null;
        try {
            buf = codec().getValueEncoder().encode(value);
            return ByteBufUtil.getBytes(buf);
        } catch (IOException ex) {
            throw new IllegalArgumentException("delay queue value cannot be encoded", ex);
        } finally {
            if (buf != null) {
                buf.release();
            }
        }
    }

    private boolean moveToDeadLetter(QueueKeys keys, String id, int attempt, byte[] payload, String reason,
            boolean verifyAttempt) {
        String text = reason == null ? "" : reason;
        Long result = script().eval(keys.due(), RScript.Mode.READ_WRITE, DEAD_LETTER_SCRIPT, RScript.ReturnType.LONG,
                keys.withDeadLetters(), utf8(id), utf8(Integer.toString(attempt)), payload,
                utf8(text.length() <= MAX_REASON_LENGTH ? text : text.substring(0, MAX_REASON_LENGTH)),
                utf8(verifyAttempt ? "1" : "0"));
        return result != null && result == 1L;
    }

    @SuppressWarnings("unchecked")
    private static <T> T decode(Codec codec, byte[] payload) throws IOException {
        ByteBuf buf = Unpooled.wrappedBuffer(payload);
        try {
            return (T) codec.getValueDecoder().decode(buf, new State());
        } finally {
            buf.release();
        }
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] bytes(Object value) {
        if (value instanceof byte[] array) {
            return array;
        }
        return utf8(String.valueOf(value));
    }

    private static String text(Object value) {
        if (value instanceof byte[] array) {
            return new String(array, StandardCharsets.UTF_8);
        }
        return String.valueOf(value);
    }

    private record QueueKeys(String due, String processing, String payloads, String attempts) {

        List<Object> all() {
            return List.of(due, processing, payloads, attempts);
        }

        List<Object> withDeadLetters() {
            String base = due.substring(0, due.length() - "due".length());
            return List.of(due, processing, payloads, attempts,
                    base + "dead", base + "dead-payloads", base + "dead-reasons");
        }
    }

    private record Reservation<T>(DelayedMessage<T> message, long nextDueMillis) {
    }
}
