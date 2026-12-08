package com.chaos.redis.id;

import com.chaos.core.id.SnowflakeNodeAllocator;
import com.chaos.core.id.SnowflakeNodeLease;
import com.chaos.redis.key.RedisKeyPrefix;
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

    private static final String RENEW_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) end return 0";

    private static final String RELEASE_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end return 0";

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final String namespace;

    private final Duration leaseTime;

    private final AtomicReference<String> renewScriptSha = new AtomicReference<>();

    private final AtomicReference<String> releaseScriptSha = new AtomicReference<>();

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
            boolean acquired = redissonClient.<String>getBucket(key, StringCodec.INSTANCE).setIfAbsent(token, leaseTime);
            if (acquired) {
                log.info("Allocated snowflake node workerId={}, datacenterId={} from Redis lease {}", slot % 32, slot / 32, key);
                return new RedisLease(key, token, slot % 32, slot / 32);
            }
        }
        throw new IllegalStateException("All " + SLOT_COUNT + " snowflake node slots in namespace '" + namespace
                + "' are leased; check for leaked instances or use a separate namespace");
    }

    String slotKey(int slot) {
        return keyPrefix.apply("chaos:snowflake-node:" + namespace + ":" + slot);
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
                return script.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.INTEGER, keys, values);
            } catch (RuntimeException ex) {
                if (ex.getMessage() != null && ex.getMessage().contains("NOSCRIPT")) {
                    shaCache.compareAndSet(sha, null);
                } else {
                    throw ex;
                }
            }
        }
        return script.eval(RScript.Mode.READ_WRITE, lua, RScript.ReturnType.INTEGER, keys, values);
    }

    /**
     * Redis 租约：后台单线程续期，故障期间拒绝发号并在 Redis 恢复后自动重新抢占槽位自愈。
     */
    private final class RedisLease implements SnowflakeNodeLease {

        private final ReentrantLock stateLock = new ReentrantLock();

        private volatile String key;

        private volatile String token;

        private volatile long workerId;

        private volatile long datacenterId;

        private final AtomicBoolean valid = new AtomicBoolean(true);

        private final AtomicBoolean closed = new AtomicBoolean(false);

        private final ScheduledExecutorService renewer;

        /**
         * 最近一次成功续期（或获取）后的租约到期时间，System.nanoTime 基准。
         */
        private volatile long expiresAtNanos;

        private RedisLease(String key, String token, long workerId, long datacenterId) {
            this.key = key;
            this.token = token;
            this.workerId = workerId;
            this.datacenterId = datacenterId;
            this.expiresAtNanos = System.nanoTime() + leaseTime.toNanos();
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
            return workerId;
        }

        @Override
        public long datacenterId() {
            return datacenterId;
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
            try {
                Long renewed = evalScriptCached(
                        renewScriptSha,
                        RENEW_SCRIPT,
                        List.of(currentKey),
                        currentToken,
                        String.valueOf(leaseTime.toMillis()));
                if (renewed != null && renewed == 1L) {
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
                int preferredSlot = (int) (datacenterId * 32 + workerId);
                for (int i = 0; i < SLOT_COUNT; i++) {
                    if (closed.get()) {
                        return;
                    }
                    int slot = (preferredSlot + i) % SLOT_COUNT;
                    String candidateKey = slotKey(slot);
                    long startedAt = System.nanoTime();
                    boolean acquired = redissonClient.<String>getBucket(candidateKey, StringCodec.INSTANCE)
                            .setIfAbsent(newToken, leaseTime);
                    if (acquired) {
                        boolean releasedOnClose = false;
                        stateLock.lock();
                        try {
                            if (closed.get()) {
                                releasedOnClose = true;
                            } else {
                                this.key = candidateKey;
                                this.token = newToken;
                                this.workerId = slot % 32;
                                this.datacenterId = slot / 32;
                                this.expiresAtNanos = startedAt + leaseTime.toNanos();
                                this.valid.set(true);
                            }
                        } finally {
                            stateLock.unlock();
                        }
                        if (releasedOnClose) {
                            releaseKeySilently(candidateKey, newToken);
                            return;
                        }
                        log.info("Re-acquired snowflake node lease workerId={}, datacenterId={} on {}",
                                this.workerId, this.datacenterId, candidateKey);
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
                        + "id generation is paused until lease is re-acquired", workerId, datacenterId, reason);
            }
        }

        @Override
        public void close() {
            String keyToRelease;
            String tokenToRelease;
            stateLock.lock();
            try {
                if (!closed.compareAndSet(false, true)) {
                    return;
                }
                valid.set(false);
                keyToRelease = this.key;
                tokenToRelease = this.token;
            } finally {
                stateLock.unlock();
            }
            renewer.shutdownNow();
            releaseKeySilently(keyToRelease, tokenToRelease);
        }

        private void releaseKeySilently(String leaseKey, String leaseToken) {
            try {
                evalScriptCached(releaseScriptSha, RELEASE_SCRIPT, List.of(leaseKey), leaseToken);
            } catch (RuntimeException ex) {
                log.warn("Failed to release snowflake node lease {}, it will expire in {}", leaseKey, leaseTime, ex);
            }
        }
    }
}
