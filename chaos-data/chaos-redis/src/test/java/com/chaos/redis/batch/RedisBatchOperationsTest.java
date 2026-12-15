package com.chaos.redis.batch;

import java.util.concurrent.CompletableFuture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.redis.key.RedisKeyPrefix;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBatch;
import org.redisson.api.RBucketAsync;
import org.redisson.api.RFuture;
import org.redisson.api.RKeysAsync;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * {@link RedisBatchOperations} 单元测试：只验证 key 前缀、过滤与结果组装，Pipeline 行为由 Redisson 保证。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisBatchOperationsTest {

    private RedissonClient redissonClient;

    private RBatch batch;

    private RedisBatchOperations operations;

    @BeforeEach
    void setUp() {
        redissonClient = mock(RedissonClient.class);
        batch = mock(RBatch.class);
        when(redissonClient.createBatch()).thenReturn(batch);
        operations = new RedisBatchOperations(redissonClient, RedisKeyPrefix.of("app"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void getStringsShouldPrefixKeysAndSkipMisses() {
        RBucketAsync<Object> hit = mock(RBucketAsync.class);
        RBucketAsync<Object> miss = mock(RBucketAsync.class);
        RFuture<Object> hitFuture = mock(RFuture.class);
        RFuture<Object> missFuture = mock(RFuture.class);
        // Redisson 4 的 RFuture 不再有 getNow()，生产代码经 toCompletableFuture() 读取已完成的结果
        when(hitFuture.toCompletableFuture()).thenReturn(CompletableFuture.completedFuture("v1"));
        when(missFuture.toCompletableFuture()).thenReturn(CompletableFuture.completedFuture(null));
        when(hit.getAsync()).thenReturn(hitFuture);
        when(miss.getAsync()).thenReturn(missFuture);
        when(batch.getBucket(eq(RedisKeyPrefix.of("app").apply("k1")), eq(StringCodec.INSTANCE))).thenReturn(hit);
        when(batch.getBucket(eq(RedisKeyPrefix.of("app").apply("k2")), eq(StringCodec.INSTANCE))).thenReturn(miss);

        Map<String, String> values = operations.getStrings(Arrays.asList("k1", null, " ", "k2"));

        assertThat(values).containsExactly(Map.entry("k1", "v1"));
        verify(batch).execute();
    }

    @Test
    void emptyInputsShouldNotTouchRedis() {
        assertThat(operations.getStrings(null)).isEmpty();
        assertThat(operations.getStrings(List.of())).isEmpty();
        assertThat(operations.getStrings(Arrays.asList(null, ""))).isEmpty();
        operations.setStrings(null, Duration.ofMinutes(1));
        operations.setStrings(Map.of(), Duration.ofMinutes(1));
        assertThat(operations.deleteKeys(null)).isZero();
        assertThat(operations.deleteKeys(List.of())).isZero();
        assertThat(operations.deleteKeys(Arrays.asList(null, " "))).isZero();

        verify(batch, never()).execute();
    }

    @Test
    @SuppressWarnings("unchecked")
    void setStringsShouldSkipInvalidEntriesAndRequirePositiveTtl() {
        RBucketAsync<Object> bucket = mock(RBucketAsync.class);
        when(batch.getBucket(anyString(), any())).thenReturn(bucket);
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("k1", "v1");
        entries.put(" ", "ignored");
        entries.put("k2", null);

        operations.setStrings(entries, Duration.ofMinutes(5));

        verify(bucket).setAsync("v1", Duration.ofMinutes(5));
        verify(batch).execute();
        assertThatThrownBy(() -> operations.setStrings(Map.of("k", "v"), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> operations.setStrings(Map.of("k", "v"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void setStringsWithOnlyInvalidEntriesShouldNotExecute() {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("k", null);

        operations.setStrings(entries, Duration.ofMinutes(5));

        verify(batch, never()).execute();
    }

    @Test
    @SuppressWarnings("unchecked")
    void deleteKeysShouldDeduplicatePrefixedKeys() {
        RKeysAsync keys = mock(RKeysAsync.class);
        RFuture<Long> future = mock(RFuture.class);
        when(batch.getKeys()).thenReturn(keys);
        when(keys.deleteAsync(any(String[].class))).thenReturn(future);
        when(future.toCompletableFuture()).thenReturn(
                CompletableFuture.completedFuture(2L), CompletableFuture.completedFuture(null));
        String k1 = RedisKeyPrefix.of("app").apply("k1");
        String k2 = RedisKeyPrefix.of("app").apply("k2");

        assertThat(operations.deleteKeys(List.of("k1", "k2", "k1"))).isEqualTo(2);
        verify(keys).deleteAsync(k1, k2);
        assertThat(operations.deleteKeys(List.of("k1"))).isZero();
    }

    @Test
    void nullPrefixShouldMeanNoPrefix() {
        RedisBatchOperations plain = new RedisBatchOperations(redissonClient, null);

        assertThat(plain.getStrings(List.of())).isEmpty();
        assertThatThrownBy(() -> new RedisBatchOperations(null, null)).isInstanceOf(NullPointerException.class);
    }
}
