package com.chaos.web.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.test.containers.ChaosContainers;
import com.chaos.web.reactive.idempotent.RedisReactiveIdempotentRepository;
import com.chaos.web.reactive.ratelimit.RedisReactiveRateLimiter;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;

/**
 * 基于真实 Redis 7 容器的 {@code chaos-web-reactive} 分布式限流与幂等互斥集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class RedisReactiveGovernanceIT {

    @Container
    private static final GenericContainer<?> REDIS = ChaosContainers.redis();

    private static LettuceConnectionFactory connectionFactory;

    private static ReactiveStringRedisTemplate reactiveRedisTemplate;

    @BeforeAll
    static void setUpRedis() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        reactiveRedisTemplate = new ReactiveStringRedisTemplate(connectionFactory);
    }

    @AfterAll
    static void tearDownRedis() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    /**
     * 验证真实 Redis Lua 脚本限流窗口并发原子计数与跨窗口自动恢复。
     */
    @Test
    void shouldEnforceAtomicLuaRateLimitAndRecoverInNextWindow() throws InterruptedException {
        RedisReactiveRateLimiter rateLimiter =
                new RedisReactiveRateLimiter(reactiveRedisTemplate, "it:web-reactive:rl:");

        // 首次调用要建立连接并加载脚本，慢机器上可能超过 1 秒，先预热
        rateLimiter.tryAcquire("warm-up", 1).block(Duration.ofSeconds(30));

        // 限流按自然秒计数：整批请求必须落在同一秒内断言才成立，跨秒时换一个 key 重试
        String key = "";
        List<Boolean> decisions = null;
        boolean sameWindow = false;
        for (int attempt = 0; attempt < 20 && !sameWindow; attempt++) {
            String candidate = "user:1001:/api/orders:" + attempt;
            long windowBefore = System.currentTimeMillis() / 1000L;
            decisions = Flux.range(0, 10)
                    .flatMap(index -> rateLimiter.tryAcquire(candidate, 3))
                    .collectList()
                    .block(Duration.ofSeconds(5));
            sameWindow = windowBefore == System.currentTimeMillis() / 1000L;
            key = candidate;
        }

        assertThat(sameWindow).as("10 个请求始终无法在同一秒内完成").isTrue();
        assertThat(decisions).isNotNull().hasSize(10);
        assertThat(decisions.stream().filter(Boolean.TRUE::equals).count()).isEqualTo(3L);
        assertThat(decisions.stream().filter(Boolean.FALSE::equals).count()).isEqualTo(7L);

        // 等待进入下一秒窗口后应重新放行
        Thread.sleep(1_100L);
        Boolean nextWindowAllowed = rateLimiter.tryAcquire(key, 3)
                .block(Duration.ofSeconds(5));
        assertThat(nextWindowAllowed).isTrue();
    }

    /**
     * 验证真实 Redis 响应式幂等仓储在高并发下的唯一占位互斥及失败释放重入。
     */
    @Test
    void shouldGuaranteeConcurrentMutualExclusionAndAllowReacquireAfterRemove() {
        RedisReactiveIdempotentRepository repository =
                new RedisReactiveIdempotentRepository(reactiveRedisTemplate, "it:web-reactive:idem:");

        List<Boolean> concurrentResults = Flux.range(0, 16)
                .flatMap(index -> repository.saveIfAbsent("t1:u1:POST:/api/orders:key-01", Duration.ofSeconds(30)))
                .collectList()
                .block(Duration.ofSeconds(5));

        assertThat(concurrentResults).isNotNull().hasSize(16);
        assertThat(concurrentResults.stream().filter(Boolean.TRUE::equals).count()).isEqualTo(1L);
        assertThat(concurrentResults.stream().filter(Boolean.FALSE::equals).count()).isEqualTo(15L);

        // 释放后允许再次成功抢占
        repository.remove("t1:u1:POST:/api/orders:key-01").block(Duration.ofSeconds(5));
        Boolean reacquired = repository.saveIfAbsent("t1:u1:POST:/api/orders:key-01", Duration.ofSeconds(30))
                .block(Duration.ofSeconds(5));
        assertThat(reacquired).isTrue();
    }

    /**
     * 验证真实 Redis 上带指纹占位的单 key 脚本：相同指纹为重复，不同指纹为载荷不一致，令牌可比较删除。
     */
    @Test
    void shouldAcquireWithFingerprintAtomically() {
        RedisReactiveIdempotentRepository repository =
                new RedisReactiveIdempotentRepository(reactiveRedisTemplate, "it:web-reactive:idem:");
        String key = "t1:u1:POST:/api/orders:fp-01";

        com.chaos.core.idempotent.IdempotentAcquisition first =
                repository.acquire(key, Duration.ofSeconds(30), "aa").block(Duration.ofSeconds(5));
        assertThat(first).isNotNull();
        assertThat(first.isAcquired()).isTrue();
        assertThat(repository.acquire(key, Duration.ofSeconds(30), "aa").block(Duration.ofSeconds(5)).outcome())
                .isEqualTo(com.chaos.core.idempotent.IdempotentAcquisition.Outcome.DUPLICATE);
        assertThat(repository.acquire(key, Duration.ofSeconds(30), "bb").block(Duration.ofSeconds(5)).outcome())
                .isEqualTo(com.chaos.core.idempotent.IdempotentAcquisition.Outcome.PAYLOAD_MISMATCH);

        repository.release(key, first.ownerToken()).block(Duration.ofSeconds(5));
        assertThat(repository.exists(key).block(Duration.ofSeconds(5))).isFalse();
    }
}
