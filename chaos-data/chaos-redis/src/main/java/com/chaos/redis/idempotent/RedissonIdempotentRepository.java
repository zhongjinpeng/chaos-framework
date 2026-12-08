package com.chaos.redis.idempotent;

import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.redisson.api.RScript;
import org.redisson.client.codec.StringCodec;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

/**
 * 基于 Redisson 的幂等 key 存储。
 *
 * <p>{@link #acquire(String, Duration)} 以随机令牌作为值执行 {@code SET NX PX}，{@link #release(String, String)}
 * 用 Lua 脚本"比较令牌后删除"，保证业务超时后失败的请求不会误删其他请求重新获取的占位。
 * 令牌按 {@link StringCodec} 存储，与 Redisson 全局编解码器无关。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedissonIdempotentRepository implements IdempotentRepository {

    /**
     * 比较并删除脚本：KEYS[1] 为占位键，ARGV[1] 为持有者令牌；值相等时删除并返回 1，否则返回 0。
     */
    static final String COMPARE_AND_DELETE_SCRIPT =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) end return 0";

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final AtomicReference<String> deleteScriptSha = new AtomicReference<>();

    /**
     * 创建不带 key 前缀的 Redisson 幂等存储。
     */
    public RedissonIdempotentRepository(RedissonClient redissonClient) {
        this(redissonClient, RedisKeyPrefix.none());
    }

    /**
     * 创建带 key 前缀的 Redisson 幂等存储。
     */
    public RedissonIdempotentRepository(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
    }

    /**
     * 使用 Redis 原子 set-if-absent 保存幂等 key。
     */
    @Override
    public boolean saveIfAbsent(String key, Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotent ttl must be positive");
        }
        return stringBucket(key).setIfAbsent("1", ttl);
    }

    /**
     * 无条件写入幂等完成标记并设置过期时间。
     */
    @Override
    public void save(String key, Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotent ttl must be positive");
        }
        stringBucket(key).set("1", ttl);
    }

    /**
     * 只读判断幂等 key 是否存在，不修改底层键值。
     */
    @Override
    public boolean exists(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        return stringBucket(key).isExists();
    }

    /**
     * 原子占位并返回随机持有者令牌。
     */
    @Override
    public Optional<String> acquire(String key, Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("idempotent ttl must be positive");
        }
        String token = UUID.randomUUID().toString();
        return stringBucket(key).setIfAbsent(token, ttl) ? Optional.of(token) : Optional.empty();
    }

    /**
     * 仅当占位仍由 {@code ownerToken} 持有时删除；空令牌（来自旧调用方）退化为直接删除。
     */
    @Override
    public void release(String key, String ownerToken) {
        if (ownerToken == null || ownerToken.isEmpty()) {
            remove(key);
            return;
        }
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        List<Object> keys = List.of(keyPrefix.apply(key));
        String sha = deleteScriptSha.get();
        if (sha == null) {
            try {
                sha = script.scriptLoad(COMPARE_AND_DELETE_SCRIPT);
            } catch (RuntimeException ignored) {
                sha = null;
            }
            if (sha != null && !sha.isBlank()) {
                deleteScriptSha.compareAndSet(null, sha);
            }
        }
        if (sha != null && !sha.isBlank()) {
            try {
                script.evalSha(RScript.Mode.READ_WRITE, sha, RScript.ReturnType.INTEGER, keys, ownerToken);
                return;
            } catch (RuntimeException ex) {
                if (ex.getMessage() != null && ex.getMessage().contains("NOSCRIPT")) {
                    deleteScriptSha.compareAndSet(sha, null);
                } else {
                    throw ex;
                }
            }
        }
        script.eval(
                RScript.Mode.READ_WRITE,
                COMPARE_AND_DELETE_SCRIPT,
                RScript.ReturnType.INTEGER,
                keys,
                ownerToken);
    }

    /**
     * 删除幂等 key。
     *
     * <p>接口默认实现是空操作。Redis 实现如果不覆盖，消费失败或 HTTP 请求失败后 key 不会释放：
     * MQ 重投被静默丢弃、用户重试被拒绝，而本地内存实现却能正常释放，开发和生产行为不一致。</p>
     */
    @Override
    public void remove(String key) {
        stringBucket(key).delete();
    }

    private RBucket<String> stringBucket(String key) {
        String prefixed = keyPrefix.apply(key);
        RBucket<String> bucket = redissonClient.getBucket(prefixed, StringCodec.INSTANCE);
        return bucket != null ? bucket : redissonClient.getBucket(prefixed);
    }
}
