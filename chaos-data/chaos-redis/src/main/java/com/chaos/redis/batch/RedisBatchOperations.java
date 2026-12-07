package com.chaos.redis.batch;

import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.redisson.api.RBatch;
import org.redisson.api.RBucketAsync;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * 基于 Redisson {@link RBatch} Pipeline 的批量读写与批量淘汰组件。
 *
 * <p>将多键读写合并为单次网络往返（RTT），避免业务循环逐键调用 Redis 引发高延迟；
 * 自动遵循 {@link RedisKeyPrefix} 统一命名空间隔离规范。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisBatchOperations {

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    /**
     * 构造带统一 key 前缀的批量操作组件。
     *
     * @param redissonClient Redisson 客户端
     * @param keyPrefix 统一 key 前缀
     */
    public RedisBatchOperations(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
    }

    /**
     * 通过单次 Pipeline 批量读取多个字符串 key，结果保留入参顺序并过滤不存在的 key。
     *
     * @param keys 逻辑 key 集合
     * @return 命中的逻辑 key 到字符串值的不可变映射
     */
    public Map<String, String> getStrings(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return Map.of();
        }
        RBatch batch = redissonClient.createBatch();
        Map<String, RFuture<String>> futures = new LinkedHashMap<>(keys.size());
        for (String key : keys) {
            if (key != null && !key.isBlank()) {
                RBucketAsync<String> bucket = batch.getBucket(keyPrefix.apply(key), StringCodec.INSTANCE);
                futures.put(key, bucket.getAsync());
            }
        }
        if (futures.isEmpty()) {
            return Map.of();
        }
        batch.execute();
        Map<String, String> resolved = new LinkedHashMap<>(futures.size());
        futures.forEach((key, future) -> {
            String val = future.getNow();
            if (val != null) {
                resolved.put(key, val);
            }
        });
        return Map.copyOf(resolved);
    }

    /**
     * 通过单次 Pipeline 批量写入带过期时间的字符串键值对。
     *
     * @param entries 逻辑 key 到字符串值的映射
     * @param ttl 过期时长，必须为正数
     */
    public void setStrings(Map<String, String> entries, Duration ttl) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        RBatch batch = redissonClient.createBatch();
        int count = 0;
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                RBucketAsync<String> bucket = batch.getBucket(keyPrefix.apply(entry.getKey()), StringCodec.INSTANCE);
                bucket.setAsync(entry.getValue(), ttl);
                count++;
            }
        }
        if (count > 0) {
            batch.execute();
        }
    }

    /**
     * 通过单次 Pipeline 批量删除一组逻辑 key。
     *
     * @param keys 待删除的逻辑 key 集合
     * @return 实际删除的 key 数量
     */
    public long deleteKeys(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return 0L;
        }
        List<String> prefixed = keys.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(keyPrefix::apply)
                .distinct()
                .toList();
        if (prefixed.isEmpty()) {
            return 0L;
        }
        RBatch batch = redissonClient.createBatch();
        RFuture<Long> deletedFuture = batch.getKeys().deleteAsync(prefixed.toArray(String[]::new));
        batch.execute();
        Long deleted = deletedFuture.getNow();
        return deleted == null ? 0L : deleted;
    }
}
