package com.chaos.redis.id;

import com.chaos.core.id.SnowflakeNodeAllocator;
import com.chaos.core.id.SnowflakeNodeLease;
import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 Redis 租约的雪花算法节点分配器。
 *
 * <p>1024 个节点槽位（workerId 0~31 × datacenterId 0~31）各对应一个 Redis 键。实例启动时从随机位置开始依次
 * {@code SET NX PX} 抢占槽位，值为本实例随机令牌；之后每隔 {@code leaseTime / 3} 用 Lua 脚本"比较令牌后续期"。</p>
 *
 * <p>自愈一致性约束：</p>
 * <ul>
 *     <li>续期失败（键被删除或已被其他实例接管）时立即把租约标记为失效，生成器随之拒绝发号；</li>
 *     <li>当 Redis 短暂故障恢复后，后台续期线程会自动重新抢占原槽位或空闲槽位并恢复租约有效性，避免实例永久变为僵尸节点；</li>
 *     <li>{@link SnowflakeNodeLease#close()} 按令牌删除槽位键并停止续期线程，应用关闭时由容器调用。</li>
 * </ul>
 *
 * <p>时间戳高水位：每个槽位另有一个高水位键（与槽位键位于同一 Cluster slot），记录持有者可能已用到的最大毫秒时间戳
 * （获取与每次续期时写入"本机当前时间 + 租期"，正常关闭时写入"本机当前时间 + 安全余量"）。新实例抢到槽位后，
 * 若本机当前时间不大于该高水位，说明上一持有者（可能时钟更快）签发过不早于此刻的 ID，复用会产生重复主键，
 * 因此立即放弃该槽位并尝试下一个。生成器从 {@code lastTimestamp = 0} 开始也因此不会与前任持有者的 ID 重叠。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedissonSnowflakeNodeAllocator implements SnowflakeNodeAllocator {

    /**
     * 节点槽位总数：5 位 workerId × 5 位 datacenterId。
     */
    static final int SLOT_COUNT = 1024;

    /**
     * 默认租期；续期周期为租期的三分之一。
     */
    public static final Duration DEFAULT_LEASE_TIME = Duration.ofSeconds(30);

    private static final Logger log = LoggerFactory.getLogger(RedissonSnowflakeNodeAllocator.class);

    /**
     * 高水位键保留时长：只要各实例间时钟偏差小于该值，新持有者就能看到前任的高水位。
     */
    static final Duration HIGH_WATER_RETENTION = Duration.ofHours(24);

    /**
     * 正常关闭时在本机当前时间上追加的余量，覆盖关闭瞬间仍在途的发号调用。
     */
    static final long CLOSE_SAFETY_MARGIN_MILLIS = 1000L;

    /**
     * 续期：令牌匹配时延长租约，并把高水位推进到 {@code max(现值, ARGV[3])}。
     */
    static final String RENEW_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "local mark = ARGV[3] "
                    + "local current = redis.call('get', KEYS[2]) "
                    + "if current and tonumber(current) > tonumber(mark) then mark = current end "
                    + "redis.call('set', KEYS[2], mark, 'PX', ARGV[4]) "
                    + "return redis.call('pexpire', KEYS[1], ARGV[2]) end return 0";

    /**
     * 正常关闭：令牌匹配时写入关闭时刻的高水位并删除槽位键。
     */
    static final String RELEASE_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "redis.call('set', KEYS[2], ARGV[2], 'PX', ARGV[3]) "
                    + "return redis.call('del', KEYS[1]) end return 0";

    /**
     * 放弃刚抢到但高水位未过的槽位：只按令牌删除槽位键，保留前任写下的高水位。
     */
    static final String ABANDON_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end return 0";

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final String namespace;

    private final Duration leaseTime;

    private final AtomicReference<String> renewScriptSha = new AtomicReference<>();

    private final AtomicReference<String> releaseScriptSha = new AtomicReference<>();

    private final AtomicReference<String> abandonScriptSha = new AtomicReference<>();

    private final Clock clock;

    /**
     * 创建分配器。
     *
     * @param redissonClient Redisson 客户端，不能为空
     * @param keyPrefix 全局键前缀，可为 {@code null}
     * @param namespace 槽位命名空间，同一命名空间内的实例共享 1024 个槽位；通常使用应用名或 ID 生成分组名
     * @param leaseTime 租期，至少 3 秒
     */
    public RedissonSnowflakeNodeAllocator(
            RedissonClient redissonClient,
            RedisKeyPrefix keyPrefix,
            String namespace,
            Duration leaseTime) {
        this(redissonClient, keyPrefix, namespace, leaseTime, Clock.systemUTC());
    }

    RedissonSnowflakeNodeAllocator(
            RedissonClient redissonClient,
            RedisKeyPrefix keyPrefix,
            String namespace,
            Duration leaseTime,
            Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("snowflake node namespace must not be blank");
        }
        this.namespace = namespace.trim();
        this.leaseTime = Objects.requireNonNull(leaseTime, "leaseTime must not be null");
        if (leaseTime.compareTo(Duration.ofSeconds(3)) < 0) {
            throw new IllegalArgumentException("snowflake node leaseTime must be at least 3 seconds");
        }
    }

    /**
     * 从随机槽位开始依次抢占，成功后启动后台续期。
     *
     * @return 已持有的租约
     * @throws IllegalStateException 1024 个槽位全部被占用时抛出
     */
    @Override
    public SnowflakeNodeLease allocate() {
        String token = UUID.randomUUID().toString();
        int start = ThreadLocalRandom.current().nextInt(SLOT_COUNT);
        for (int i = 0; i < SLOT_COUNT; i++) {
            int slot = (start + i) % SLOT_COUNT;
            String key = slotKey(slot);
            long startedAt = System.nanoTime();
            Long issuableUntil = tryAcquireSlot(slot, token);
            if (issuableUntil != null) {
                log.info("Allocated snowflake node workerId={}, datacenterId={} from Redis lease {}", slot % 32, slot / 32, key);
                return new RedisLease(key, token, slot % 32, slot / 32, startedAt, issuableUntil);
            }
        }
        throw new IllegalStateException("All " + SLOT_COUNT + " snowflake node slots in namespace '" + namespace
                + "' are leased or still cooling down after a previous holder; check for leaked instances "
                + "or use a separate namespace");
    }

    /**
     * 抢占槽位并校验时间戳高水位。
     *
     * @return 成功时返回本次写入的高水位（本机当前时间 + 租期）；槽位被占用或高水位未过时返回 {@code null}
     */
    private Long tryAcquireSlot(int slot, String token) {
        String key = slotKey(slot);
        boolean acquired = redissonClient.<String>getBucket(key, StringCodec.INSTANCE).setIfAbsent(token, leaseTime);
        if (!acquired) {
            return null;
        }
        // 槽位已由本实例独占，高水位只会由本实例改写，此后读取的值不会被并发推进。
        String highWaterKey = highWaterKey(key);
        try {
            long now = clock.millis();
            String previous = redissonClient.<String>getBucket(highWaterKey, StringCodec.INSTANCE).get();
            if (previous != null && parseMillis(previous) >= now) {
                log.debug("Skipping snowflake node slot {}: previous holder may have issued ids up to {} (now {})",
                        key, previous, now);
                abandonSlot(key, token);
                return null;
            }
            long issuableUntil = now + leaseTime.toMillis();
            redissonClient.<String>getBucket(highWaterKey, StringCodec.INSTANCE)
                    .set(String.valueOf(issuableUntil), HIGH_WATER_RETENTION);
            return issuableUntil;
        } catch (RuntimeException ex) {
            abandonSlot(key, token);
            throw ex;
        }
    }

    private void abandonSlot(String key, String token) {
        try {
            evalScriptCached(abandonScriptSha, ABANDON_SCRIPT, List.of(key), token);
        } catch (RuntimeException ex) {
            log.warn("Failed to abandon snowflake node slot {}, it will expire in {}", key, leaseTime, ex);
        }
    }

    private static long parseMillis(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            // 无法识别的高水位按"尚未安全"处理，宁可换槽位也不冒重复 ID 的风险。
            return Long.MAX_VALUE;
        }
    }

    String slotKey(int slot) {
        return keyPrefix.apply("chaos:snowflake-node:" + namespace + ":" + slot);
    }

    /**
     * 槽位高水位键：与槽位键落在同一个 Redis Cluster hash slot，便于在同一 Lua 脚本内访问。
     *
     * <p>槽位键自带 hash tag（例如前缀为 {@code {app}:}）时直接追加后缀即可共享该 tag；否则把整个槽位键作为 hash tag，
     * 其 CRC16 与槽位键本身一致。</p>
     */
    static String highWaterKey(String slotKey) {
        int open = slotKey.indexOf('{');
        if (open >= 0) {
            int close = slotKey.indexOf('}', open + 1);
            if (close > open + 1) {
                return slotKey + ":hwm";
            }
        }
        return "{" + slotKey + "}:hwm";
    }

    private Long evalScriptCached(
            AtomicReference<String> shaCache,
            String lua,
            List<Object> keys,
            Object... values) {
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        String sha = shaCache.get();
        if (sha == null) {
            try {
                sha = script.scriptLoad(lua);
            } catch (RuntimeException ignored) {
                sha = null;
            }
            if (sha != null && !sha.isBlank()) {
                shaCache.compareAndSet(null, sha);
            }
        }
        if (sha != null && !sha.isBlank()) {
            try {
                return script.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.LONG, keys, values);
            } catch (RuntimeException ex) {
                if (ex.getMessage() != null && ex.getMessage().contains("NOSCRIPT")) {
                    shaCache.compareAndSet(sha, null);
                } else {
                    throw ex;
                }
            }
        }
        return script.eval(RScript.Mode.READ_WRITE, lua, RScript.ReturnType.LONG, keys, values);
    }

    /**
     * Redis 租约：后台单线程续期，故障期间拒绝发号并在 Redis 恢复后自动重新抢占槽位自愈。
     */
    private final class RedisLease implements SnowflakeNodeLease {

        private final ReentrantLock stateLock = new ReentrantLock();

        private volatile String key;

        private volatile String token;

        /**
         * 当前槽位（datacenterId * 32 + workerId）。只用一个字段保存，保证读到的节点组合来自同一个槽位。
         */
        private volatile int slot;

        private final AtomicBoolean valid = new AtomicBoolean(true);

        private final AtomicBoolean closed = new AtomicBoolean(false);

        private final ScheduledExecutorService renewer;

        /**
         * 最近一次成功续期（或获取）后的租约到期时间，System.nanoTime 基准。
         */
        private volatile long expiresAtNanos;

        /**
         * 本实例写入过的最大高水位（墙上时钟毫秒），关闭时用于避免因本机时钟回拨把高水位写小。
         */
        private volatile long maxIssuableMillis;

        private RedisLease(
                String key, String token, long workerId, long datacenterId, long startedAtNanos, long issuableUntil) {
            this.key = key;
            this.token = token;
            this.slot = (int) (datacenterId * 32 + workerId);
            this.expiresAtNanos = startedAtNanos + leaseTime.toNanos();
            this.maxIssuableMillis = issuableUntil;
            this.renewer = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "chaos-snowflake-lease-renewer");
                thread.setDaemon(true);
                return thread;
            });
            long period = Math.max(leaseTime.toMillis() / 3, 1);
            renewer.scheduleAtFixedRate(this::renew, period, period, TimeUnit.MILLISECONDS);
        }

        @Override
        public long workerId() {
            return slot % 32;
        }

        @Override
        public long datacenterId() {
            return slot / 32;
        }

        @Override
        public long nodeId() {
            return slot;
        }

        @Override
        public boolean isValid() {
            // 双重保护：续期线程卡住时，也按本地到期时间判定失效。
            return !closed.get() && valid.get() && System.nanoTime() < expiresAtNanos;
        }

        private void renew() {
            if (closed.get()) {
                return;
            }
            if (!valid.get()) {
                tryReacquire();
                return;
            }
            long startedAt = System.nanoTime();
            String currentKey = this.key;
            String currentToken = this.token;
            long issuableUntil = clock.millis() + leaseTime.toMillis();
            try {
                Long renewed = evalScriptCached(
                        renewScriptSha,
                        RENEW_SCRIPT,
                        List.of(currentKey, highWaterKey(currentKey)),
                        currentToken,
                        String.valueOf(leaseTime.toMillis()),
                        String.valueOf(issuableUntil),
                        String.valueOf(HIGH_WATER_RETENTION.toMillis()));
                if (renewed != null && renewed == 1L) {
                    maxIssuableMillis = Math.max(maxIssuableMillis, issuableUntil);
                    expiresAtNanos = startedAt + leaseTime.toNanos();
                } else {
                    invalidate("lease key was lost or taken over by another instance");
                    tryReacquire();
                }
            } catch (RuntimeException ex) {
                long remaining = expiresAtNanos - System.nanoTime();
                if (remaining < leaseTime.toNanos() / 3) {
                    invalidate("renewal failed and the remaining lease is too short: " + ex.getMessage());
                } else {
                    log.warn("Snowflake node lease renewal failed, will retry: key={}", currentKey, ex);
                }
            }
        }

        private void tryReacquire() {
            if (closed.get()) {
                return;
            }
            try {
                String newToken = UUID.randomUUID().toString();
                int preferredSlot = this.slot;
                for (int i = 0; i < SLOT_COUNT; i++) {
                    if (closed.get()) {
                        return;
                    }
                    int candidate = (preferredSlot + i) % SLOT_COUNT;
                    String candidateKey = slotKey(candidate);
                    long startedAt = System.nanoTime();
                    Long issuableUntil = tryAcquireSlot(candidate, newToken);
                    if (issuableUntil != null) {
                        boolean releasedOnClose = false;
                        stateLock.lock();
                        try {
                            if (closed.get()) {
                                releasedOnClose = true;
                            } else {
                                this.key = candidateKey;
                                this.token = newToken;
                                this.slot = candidate;
                                this.expiresAtNanos = startedAt + leaseTime.toNanos();
                                this.maxIssuableMillis = issuableUntil;
                                this.valid.set(true);
                            }
                        } finally {
                            stateLock.unlock();
                        }
                        if (releasedOnClose) {
                            releaseKeySilently(candidateKey, newToken, issuableUntil);
                            return;
                        }
                        log.info("Re-acquired snowflake node lease workerId={}, datacenterId={} on {}",
                                candidate % 32, candidate / 32, candidateKey);
                        return;
                    }
                }
            } catch (RuntimeException ex) {
                log.warn("Snowflake node lease re-acquisition failed, will retry on next tick: namespace={}",
                        namespace, ex);
            }
        }

        private void invalidate(String reason) {
            if (valid.compareAndSet(true, false)) {
                log.error("Snowflake node lease workerId={}, datacenterId={} is temporarily lost ({}); "
                        + "id generation is paused until lease is re-acquired", workerId(), datacenterId(), reason);
            }
        }

        @Override
        public void close() {
            String keyToRelease;
            String tokenToRelease;
            long issuedUntil;
            stateLock.lock();
            try {
                if (!closed.compareAndSet(false, true)) {
                    return;
                }
                valid.set(false);
                keyToRelease = this.key;
                tokenToRelease = this.token;
                issuedUntil = this.maxIssuableMillis;
            } finally {
                stateLock.unlock();
            }
            renewer.shutdownNow();
            // 已停止发号：高水位收敛到"当前时间 + 余量"，让槽位尽快可被复用；本机时钟回拨时不低于已写入的租期上界。
            long nowMillis = clock.millis();
            long lastRenewedAt = issuedUntil - leaseTime.toMillis();
            long mark = nowMillis < lastRenewedAt ? issuedUntil : nowMillis + CLOSE_SAFETY_MARGIN_MILLIS;
            releaseKeySilently(keyToRelease, tokenToRelease, mark);
        }

        private void releaseKeySilently(String leaseKey, String leaseToken, long highWaterMark) {
            try {
                evalScriptCached(releaseScriptSha, RELEASE_SCRIPT, List.of(leaseKey, highWaterKey(leaseKey)),
                        leaseToken, String.valueOf(highWaterMark), String.valueOf(HIGH_WATER_RETENTION.toMillis()));
            } catch (RuntimeException ex) {
                log.warn("Failed to release snowflake node lease {}, it will expire in {}", leaseKey, leaseTime, ex);
            }
        }
    }
}
