package com.chaos.redis.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.chaos.core.push.PushMessage;
import com.chaos.redis.number.RedisSequenceStore;
import com.chaos.redis.push.RedisPushRelay;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 真实 Redis 上的单号计数器（INCR + 过期）与 SSE 推送跨实例转发（Pub/Sub）。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class RedisSequenceAndPushIT {

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
    }

    @AfterAll
    static void disconnect() {
        connectionFactory.destroy();
    }

    @Test
    void sequenceShouldIncrementAndExpire() {
        StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
        RedisSequenceStore store = new RedisSequenceStore(template, "it:");

        assertThat(store.next("bizno:order:20261205", Duration.ofDays(2))).isEqualTo(1);
        assertThat(store.next("bizno:order:20261205", Duration.ofDays(2))).isEqualTo(2);
        assertThat(template.getExpire("it:bizno:order:20261205")).isPositive();
        assertThat(store.next("bizno:contract:all", null)).isEqualTo(1);
        assertThat(template.getExpire("it:bizno:contract:all")).isEqualTo(-1);
    }

    @Test
    void pushMessageShouldReachSubscribersOnEveryInstance() {
        StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
        RedisPushRelay instanceA = new RedisPushRelay(template, "it:chaos:push", new ObjectMapper());
        RedisPushRelay instanceB = new RedisPushRelay(template, "it:chaos:push", new ObjectMapper());
        List<PushMessage> receivedByB = new CopyOnWriteArrayList<>();
        instanceB.subscribe(receivedByB::add);
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(instanceB, ChannelTopic.of("it:chaos:push"));
        container.afterPropertiesSet();
        container.start();
        try {
            PushMessage message = new PushMessage("t1", "alice", "order-paid", "{\"orderNo\":\"A1\"}");
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                instanceA.publish(message);
                assertThat(receivedByB).contains(message);
            });
        } finally {
            container.stop();
        }
    }
}
