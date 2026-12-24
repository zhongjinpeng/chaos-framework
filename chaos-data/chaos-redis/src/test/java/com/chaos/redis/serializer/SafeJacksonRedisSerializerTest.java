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

    @Test
    void shouldRejectOrdinaryClassOutsideAllowlist() {
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer();
        byte[] payload = "{\"@class\":\"java.awt.Point\",\"x\":1,\"y\":2}".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> serializer.deserialize(payload))
                .isInstanceOf(SerializationException.class);
    }

    @Test
    void shouldRejectDeniedClassEvenWhenItsPackageIsExplicitlyAllowed() {
        byte[] payload = "{\"@class\":\"javax.script.SimpleBindings\"}".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> new SafeJacksonRedisSerializer().deserialize(payload))
                .isInstanceOf(SerializationException.class);
        // 黑名单优先于白名单：即使业务把 javax.script. 登记进白名单也不放行。
        assertThatThrownBy(() -> new SafeJacksonRedisSerializer(List.of("javax.script.")).deserialize(payload))
                .isInstanceOf(SerializationException.class);
        // java.lang. 在默认白名单内，但 ProcessBuilder 属于黑名单。
        byte[] processBuilder = "{\"@class\":\"java.lang.ProcessBuilder\",\"command\":[\"java.util.ArrayList\",[\"id\"]]}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> new SafeJacksonRedisSerializer().deserialize(processBuilder))
                .isInstanceOf(SerializationException.class);
    }

    @Test
    void shouldRejectUntrustedClassNestedInsideAllowedContainers() {
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer();
        byte[] nestedInMap = ("{\"@class\":\"java.util.HashMap\","
                + "\"p\":{\"@class\":\"java.awt.Point\",\"x\":1,\"y\":2}}").getBytes(StandardCharsets.UTF_8);
        byte[] nestedInList = ("[\"java.util.ArrayList\",[{\"@class\":\"javax.script.SimpleBindings\"}]]")
                .getBytes(StandardCharsets.UTF_8);
        byte[] nestedInAllowedBean = ("{\"@class\":\"" + Holder.class.getName() + "\","
                + "\"value\":{\"@class\":\"java.awt.Point\",\"x\":1,\"y\":2}}").getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> serializer.deserialize(nestedInMap))
                .isInstanceOf(SerializationException.class);
        assertThatThrownBy(() -> serializer.deserialize(nestedInList))
                .isInstanceOf(SerializationException.class);
        assertThatThrownBy(() -> serializer.deserialize(nestedInAllowedBean))
                .isInstanceOf(SerializationException.class);
    }

    @Test
    void shouldAllowExplicitlyRegisteredBusinessPackageAndNestedAllowedValues() {
        SafeJacksonRedisSerializer serializer = new SafeJacksonRedisSerializer(List.of("java.awt.Point"));
        java.util.Map<String, Object> original = new java.util.HashMap<>();
        original.put("point", new java.awt.Point(1, 2));
        original.put("orders", new java.util.ArrayList<>(List.of(
                new SampleOrderCacheValue(1L, "ORD-01", Instant.parse("2026-12-04T00:00:00Z")))));
        original.put("holder", new Holder("text"));

        Object restored = serializer.deserialize(serializer.serialize(original));

        assertThat(restored).isEqualTo(original);
    }

    public record SampleOrderCacheValue(Long orderId, String orderNo, Instant createdAt) {
    }

    public record Holder(Object value) {
    }
}
