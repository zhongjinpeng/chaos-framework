package com.chaos.redis.serializer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.SerializationException;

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

    @Test
    void shouldBlockUntrustedPackagesByAllowlistAndRejectWildcard() {
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer();
        byte[] untrustedPayload = "{\"@class\":\"org.springframework.context.support.ClassPathXmlApplicationContext\"}"
                .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> serializer.deserialize(untrustedPayload))
                .isInstanceOf(SerializationException.class);
        assertThatThrownBy(() -> new SafeJacksonRedisSerializer(List.of("*")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    public record SampleOrderCacheValue(Long orderId, String orderNo, Instant createdAt) {
    }
}
