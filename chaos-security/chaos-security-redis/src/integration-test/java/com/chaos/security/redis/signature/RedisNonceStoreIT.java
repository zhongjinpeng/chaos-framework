package com.chaos.security.redis.signature;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 真实 Redis 上的 nonce 防重放：两个实例共享同一 Redis 时，同一 nonce 只能使用一次。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class RedisNonceStoreIT {

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(6379);

    @Test
    void nonceShouldBeUsableOnceAcrossInstances() {
        LettuceConnectionFactory connectionFactory = new LettuceConnectionFactory(REDIS.getHost(),
                REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        try {
            StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
            RedisNonceStore instanceA = new RedisNonceStore(template);
            RedisNonceStore instanceB = new RedisNonceStore(template);

            assertThat(instanceA.markIfAbsent("partner-a", "nonce-0001", Duration.ofMinutes(10))).isTrue();
            assertThat(instanceB.markIfAbsent("partner-a", "nonce-0001", Duration.ofMinutes(10))).isFalse();
            assertThat(instanceB.markIfAbsent("partner-b", "nonce-0001", Duration.ofMinutes(10))).isTrue();
            assertThat(template.getExpire(RedisNonceStore.KEY_PREFIX + "partner-a:nonce-0001")).isPositive();
        } finally {
            connectionFactory.destroy();
        }
    }
}
