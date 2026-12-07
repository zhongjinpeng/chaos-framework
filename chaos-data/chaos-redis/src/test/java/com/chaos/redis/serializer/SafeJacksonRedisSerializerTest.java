package com.chaos.redis.serializer;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * {@link SafeJacksonRedisSerializer} 安全序列化单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class SafeJacksonRedisSerializerTest {

    @Test
    void shouldRoundTripJavaRecordsAndInstantWithSafeJacksonSerializer() {
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer();
        SampleOrderCacheValue original = new SampleOrderCacheValue(1001L, "ORD-01", Instant.parse("2026-12-04T00:00:00Z"));

        byte[] bytes = serializer.serialize(original);
        Object restored = serializer.deserialize(bytes);

        assertThat(restored).isEqualTo(original);
        assertThat(SafeJacksonRedisSerializer.isDeniedClass("javax.naming.InitialContext")).isTrue();
        assertThat(SafeJacksonRedisSerializer.isDeniedClass(SampleOrderCacheValue.class.getName())).isFalse();
    }

    public record SampleOrderCacheValue(Long orderId, String orderNo, Instant createdAt) {
    }
}
