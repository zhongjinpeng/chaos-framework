package com.chaos.ai.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ProviderPayload;
import com.chaos.ai.ToolCall;
import com.chaos.ai.support.ToolConfirmation;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 真实 Redis 上的会话历史（列表裁剪、过期、厂商原始内容往返）与 token 配额计数。
 *
 * @author Michael
 * @since 4.1.0
 */
@Testcontainers
class RedisAiStoresIT {

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(6379);

    private static RedissonClient redissonClient;

    @BeforeAll
    static void connect() {
        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        redissonClient = Redisson.create(config);
    }

    @AfterAll
    static void disconnect() {
        redissonClient.shutdown();
    }

    @Test
    void chatMemoryShouldKeepRecentMessagesWithTtl() {
        RedisChatMemory memory = new RedisChatMemory(redissonClient, 3, Duration.ofMinutes(5));
        String key = "it:chat:t1:u1:support:s1";
        ChatMessage assistant = ChatMessage.assistant("查询中", List.of(new ToolCall("c1", "order", "{\"orderNo\":\"1\"}")),
                new ProviderPayload("anthropic.message.v1", "{\"role\":\"assistant\"}"));

        memory.append(key, List.of(ChatMessage.user("你好"), ChatMessage.assistant("你好，有什么可以帮你？")));
        memory.append(key, List.of(ChatMessage.user("订单 1 到哪了"), assistant, ChatMessage.toolResult("c1", "{}")));

        assertThat(memory.load(key)).containsExactly(ChatMessage.user("订单 1 到哪了"), assistant,
                ChatMessage.toolResult("c1", "{}"));
        assertThat(redissonClient.getKeys().remainTimeToLive(key)).isPositive();

        memory.append(key, List.of());
        memory.clear(key);
        assertThat(memory.load(key)).isEmpty();
        assertThat(memory.load("it:chat:missing")).isEmpty();
    }

    @Test
    void tokenUsageStoreShouldAccumulateAndExpire() {
        RedisTokenUsageStore store = new RedisTokenUsageStore(redissonClient);
        String key = "it:quota:user:u1:20261210";

        assertThat(store.get(key)).isZero();
        assertThat(store.add(key, 120, Duration.ofHours(48))).isEqualTo(120);
        assertThat(store.add(key, 30, Duration.ofHours(48))).isEqualTo(150);
        assertThat(store.get(key)).isEqualTo(150);
        assertThat(redissonClient.getKeys().remainTimeToLive(key)).isPositive();
    }

    @Test
    void toolCallClaimShouldBeExclusiveUntilReleased() {
        RedisChatMemory memory = new RedisChatMemory(redissonClient, 3, Duration.ofMinutes(5));
        String key = "it:chat:t1:u1:support:claim";

        assertThat(memory.claimToolCall(key, "c1")).isTrue();
        assertThat(memory.claimToolCall(key, "c1")).isFalse();
        assertThat(redissonClient.getKeys().remainTimeToLive(key + ":claim:c1")).isPositive();
        memory.releaseToolCall(key, "c1");
        assertThat(memory.claimToolCall(key, "c1")).isTrue();
    }

    @Test
    void toolConfirmationShouldRoundTripAndBeRemovedOnce() {
        RedisToolConfirmationStore store = new RedisToolConfirmationStore(redissonClient, "it:confirmation:");
        ToolConfirmation confirmation = new ToolConfirmation("c1", "cancel", "{\"orderNo\":\"A1\"}", "t1", "alice",
                Instant.parse("2026-12-21T00:00:00Z"));
        store.save(confirmation, Duration.ofMinutes(5));
        assertThat(store.find("c1")).contains(confirmation);
        assertThat(redissonClient.getKeys().remainTimeToLive("it:confirmation:c1")).isPositive();
        assertThat(store.remove("c1")).isTrue();
        assertThat(store.remove("c1")).isFalse();
        assertThat(store.find("c1")).isEmpty();
    }
}
