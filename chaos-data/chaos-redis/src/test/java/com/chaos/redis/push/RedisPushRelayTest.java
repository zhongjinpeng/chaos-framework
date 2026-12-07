package com.chaos.redis.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.chaos.core.push.PushMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * {@link RedisPushRelay} 单元测试：发布的 JSON 能被其他实例还原。
 *
 * @author Michael
 * @since 1.0.0
 */
class RedisPushRelayTest {

    @Test
    void publishedMessageShouldRoundTripThroughChannel() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RedisPushRelay relay = new RedisPushRelay(redisTemplate, "app:chaos:push", new ObjectMapper());
        List<PushMessage> received = new ArrayList<>();
        relay.subscribe(received::add);
        PushMessage message = new PushMessage("tenant-a", "alice", "order-paid", "{\"orderNo\":\"A1\"}");

        relay.publish(message);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq("app:chaos:push"), json.capture());
        relay.onMessage(new DefaultMessage("app:chaos:push".getBytes(StandardCharsets.UTF_8),
                json.getValue().getBytes(StandardCharsets.UTF_8)), null);

        assertThat(received).containsExactly(message);
    }

    @Test
    void malformedMessageShouldBeIgnored() {
        RedisPushRelay relay = new RedisPushRelay(mock(StringRedisTemplate.class), "c", new ObjectMapper());
        List<PushMessage> received = new ArrayList<>();
        relay.subscribe(received::add);

        relay.onMessage(new DefaultMessage("c".getBytes(StandardCharsets.UTF_8),
                "not-json".getBytes(StandardCharsets.UTF_8)), null);

        assertThat(received).isEmpty();
    }
}
