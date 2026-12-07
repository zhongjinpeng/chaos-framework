package com.chaos.autoconfigure.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.util.LinkedMultiValueMap;

/**
 * {@link RedisSerializationSupport#authorizationJdkSerializer()} 白名单反序列化单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisSerializationSupportTest {

    private final RedisSerializer<Object> serializer = RedisSerializationSupport.authorizationJdkSerializer();

    @Test
    void shouldRoundTripAllowlistedTypes() {
        Instant now = Instant.parse("2026-12-05T00:00:00Z");

        assertThat(serializer.deserialize(serializer.serialize("safe-string"))).isEqualTo("safe-string");
        assertThat(serializer.deserialize(serializer.serialize(now))).isEqualTo(now);
    }

    @Test
    void shouldRejectClassOutsideAllowlist() throws Exception {
        LinkedMultiValueMap<String, String> notAllowlisted = new LinkedMultiValueMap<>();
        notAllowlisted.add("key", "value");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(notAllowlisted);
        }

        assertThatThrownBy(() -> serializer.deserialize(bytes.toByteArray()))
                .isInstanceOf(SerializationException.class)
                .hasMessageContaining("Blocked unauthorized class");
    }

    @Test
    void shouldTreatEmptyBytesAsNull() {
        assertThat(serializer.serialize(null)).isEmpty();
        assertThat(serializer.deserialize(new byte[0])).isNull();
    }
}
