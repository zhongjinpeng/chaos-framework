package com.chaos.redis.batch;

import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
 * <p>将多键读写合并为分片 Pipeline 网络往返（RTT），避免业务循环逐键调用 Redis 引发高延迟，
 * 同时通过分片上限（默认每批 500 键）避免超大批量一次性塞爆客户端内存或阻塞单线程 Redis；
 * 自动遵循 {@link RedisKeyPrefix} 统一命名空间隔离规范。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class RedisBatchOperations {

    private static final int DEFAULT_CHUNK_SIZE = 500;

    private final RedissonClient redissonClient;

    private final RedisKeyPrefix keyPrefix;

    private final int chunkSize;

    /**
     * 构造带统一 key 前缀的批量操作组件。
     *
     * @param redissonClient Redisson 客户端
     * @param keyPrefix 统一 key 前缀
     */
    public RedisBatchOperations(RedissonClient redissonClient, RedisKeyPrefix keyPrefix) {
        this(redissonClient, keyPrefix, DEFAULT_CHUNK_SIZE);
    }

    /**
     * 构造带自定义单批大小上限的批量操作组件。
     *
     * @param redissonClient Redisson 客户端
     * @param keyPrefix 统一 key 前缀
     * @param chunkSize 单次 Pipeline 最大键数量（必须大于 0）
     */
    public RedisBatchOperations(RedissonClient redissonClient, RedisKeyPrefix keyPrefix, int chunkSize) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.keyPrefix = keyPrefix == null ? RedisKeyPrefix.none() : keyPrefix;
        if (chunkSize < 1) {
            throw new IllegalArgumentException("chunkSize must be positive");
        }
        this.chunkSize = chunkSize;
    }

    /**
     * 通过分片 Pipeline 批量读取多个字符串 key，自动去重、保留入参顺序并过滤不存在的 key。
     *
     * @param keys 逻辑 key 集合
     * @return 命中的逻辑 key 到字符串值的不可变映射
     */
    public Map<String, String> getStrings(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return Map.of();
        }
        LinkedHashSet<String> uniqueKeys = new LinkedHashSet<>(keys.size());
        for (String key : keys) {
            if (key != null && !key.isBlank()) {
                uniqueKeys.add(key);
            }
        }
        if (uniqueKeys.isEmpty()) {
            return Map.of();
        }
        List<String> keyList = new ArrayList<>(uniqueKeys);
        Map<String, String> resolved = new LinkedHashMap<>(keyList.size());
        for (int offset = 0; offset < keyList.size(); offset += chunkSize) {
            int end = Math.min(offset + chunkSize, keyList.size());
            RBatch batch = redissonClient.createBatch();
            Map<String, RFuture<String>> futures = new LinkedHashMap<>(end - offset);
            for (int i = offset; i < end; i++) {
                String key = keyList.get(i);
                RBucketAsync<String> bucket = batch.getBucket(keyPrefix.apply(key), StringCodec.INSTANCE);
                futures.put(key, bucket.getAsync());
            }
            batch.execute();
            futures.forEach((key, future) -> {
                String val = future.toCompletableFuture().getNow(null);
                if (val != null) {
                    resolved.put(key, val);
                }
            });
        }
        return Map.copyOf(resolved);
    }

    /**
     * 通过分片 Pipeline 批量写入带过期时间的字符串键值对。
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
        List<Map.Entry<String, String>> validEntries = new ArrayList<>(entries.size());
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                validEntries.add(entry);
            }
        }
        if (validEntries.isEmpty()) {
            return;
        }
        for (int offset = 0; offset < validEntries.size(); offset += chunkSize) {
            int end = Math.min(offset + chunkSize, validEntries.size());
            RBatch batch = redissonClient.createBatch();
            for (int i = offset; i < end; i++) {
                Map.Entry<String, String> entry = validEntries.get(i);
                RBucketAsync<String> bucket = batch.getBucket(keyPrefix.apply(entry.getKey()), StringCodec.INSTANCE);
                bucket.setAsync(entry.getValue(), ttl);
            }
            batch.execute();
        }
    }

    /**
     * 通过分片 Pipeline 批量删除一组逻辑 key。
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
        long totalDeleted = 0L;
        for (int offset = 0; offset < prefixed.size(); offset += chunkSize) {
            int end = Math.min(offset + chunkSize, prefixed.size());
            List<String> slice = prefixed.subList(offset, end);
            RBatch batch = redissonClient.createBatch();
            RFuture<Long> deletedFuture = batch.getKeys().deleteAsync(slice.toArray(String[]::new));
            batch.execute();
            Long deleted = deletedFuture.toCompletableFuture().getNow(null);
            if (deleted != null) {
                totalDeleted += deleted;
            }
        }
        return totalDeleted;
    }
}
