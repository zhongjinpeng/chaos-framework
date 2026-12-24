package com.chaos.autoconfigure.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.autoconfigure.web.ChaosWebAutoConfiguration;
import com.chaos.core.context.RequestContext;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.push.PushTicketStore;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.redis.cache.CacheAsideTemplate;
import com.chaos.redis.cache.TwoLevelCacheManager;
import com.chaos.redis.idempotent.RedissonIdempotentRepository;
import com.chaos.redis.key.CacheKeyStrategy;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.key.TenantAwareCacheKeyStrategy;
import com.chaos.redis.listener.OrderedRedisMessageListenerContainer;
import com.chaos.redis.push.RedisPushTicketStore;
import com.chaos.redis.ratelimit.RedissonRateLimiter;
import com.chaos.redis.serializer.SafeJacksonRedisSerializer;
import com.chaos.test.redis.InMemoryRedisTemplates;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import com.chaos.redis.json.RedisJsonOperations;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.interceptor.CacheAspectSupport;
import org.springframework.cache.support.NullValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * Redis 自动装配测试。
 */
class ChaosRedisAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(RedissonClient.class, () -> mock(RedissonClient.class))
            .withConfiguration(AutoConfigurations.of(
                    ChaosRedisAutoConfiguration.class,
                    ChaosRedisCacheAsideAutoConfiguration.class,
                    ChaosWebAutoConfiguration.class
            ));

    @AfterEach
    void clearContext() {
        RequestContext.clear();
    }

    /**
     * Redis 自动装配必须在 Redisson 之后、Web 默认实现之前执行。
     */
    @Test
    void shouldDeclareRequiredAutoConfigurationOrder() {
        AutoConfiguration annotation = ChaosRedisAutoConfiguration.class.getAnnotation(AutoConfiguration.class);

        assertThat(annotation.afterName())
                .contains("org.redisson.spring.starter.RedissonAutoConfigurationV4");
        assertThat(annotation.beforeName())
                .contains("com.chaos.autoconfigure.web.ChaosWebAutoConfiguration",
                        "com.chaos.autoconfigure.gateway.ChaosGatewayAutoConfiguration");
    }

    /**
     * key 前缀应绑定到所有 Redis 组件与默认租户感知缓存 key 策略，并支持关闭租户隔离回退。
     */
    @Test
    void shouldBindKeyPrefix() {
        contextRunner.withPropertyValues(
                        "chaos.redis.key-prefix=order-service",
                        "chaos.redis.global-cache-names=sys_dict")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RedisKeyPrefix.class).value()).isEqualTo("order-service:");
                    CacheKeyStrategy strategy = context.getBean(CacheKeyStrategy.class);
                    assertThat(strategy).isInstanceOf(TenantAwareCacheKeyStrategy.class);
                    assertThat(strategy.build("user", "1")).isEqualTo("order-service:global:user:1");

                    RequestContext.setTenantId("t1");
                    assertThat(strategy.build("user", "1")).isEqualTo("order-service:t:t1:user:1");
                    assertThat(strategy.build("sys_dict", "gender")).isEqualTo("order-service:global:sys_dict:gender");
                });

        contextRunner.withPropertyValues(
                        "chaos.redis.key-prefix=order-service",
                        "chaos.redis.tenant-isolation-enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(CacheKeyStrategy.class).build("user", "1"))
                            .isEqualTo("order-service:user:1");
                });
    }

    /**
     * 普通 RedisTemplate 的 key 必须可读，value 与 hash value 必须显式配置序列化器。
     */
    @Test
    void shouldConfigureRedisTemplateSerializers() {
        contextRunner
                .withBean("redisTemplate", RedisTemplate.class, InMemoryRedisTemplates::create)
                .run(context -> {
                    RedisTemplate<?, ?> template = context.getBean("redisTemplate", RedisTemplate.class);
                    assertThat(template.getKeySerializer()).isInstanceOf(StringRedisSerializer.class);
                    assertThat(template.getHashKeySerializer()).isInstanceOf(StringRedisSerializer.class);
                    assertThat(template.getValueSerializer()).isInstanceOf(SafeJacksonRedisSerializer.class);
                    assertThat(template.getHashValueSerializer()).isInstanceOf(SafeJacksonRedisSerializer.class);
                });
    }

    /**
     * 生产模式应使用 Redisson 限流和幂等实现，而不是本地内存实现。
     */
    @Test
    void shouldUseRedissonImplementationsInProductionMode() {
        contextRunner.withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RateLimiter.class);
                    assertThat(context.getBean(RateLimiter.class)).isInstanceOf(RedissonRateLimiter.class);
                    assertThat(context).hasSingleBean(IdempotentRepository.class);
                    assertThat(context.getBean(IdempotentRepository.class))
                            .isInstanceOf(RedissonIdempotentRepository.class);
                });
    }

    /**
     * key 前缀应同步应用到 Spring Cache 的 RedisCacheManager 默认 key 前缀。
     */
    @Test
    void shouldApplyKeyPrefixToSpringCacheManagerBuilder() {
        contextRunner.withPropertyValues("chaos.redis.key-prefix=order-service")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RedisCacheManagerBuilderCustomizer.class);
                    RedisCacheManagerBuilderCustomizer customizer =
                            context.getBean(RedisCacheManagerBuilderCustomizer.class);
                    RedisCacheManager.RedisCacheManagerBuilder builder = RedisCacheManager.builder(
                                    mock(RedisConnectionFactory.class))
                            .cacheDefaults(RedisCacheConfiguration.defaultCacheConfig());
                    customizer.customize(builder);
                    assertThat(builder.cacheDefaults().getKeyPrefixFor("user"))
                            .isEqualTo("order-service:user::");
                });
    }

    /**
     * 未开启两级缓存的 @Cacheable 同样按租户隔离：key 带租户段，全局缓存名与无租户上下文保持原格式，
     * 关闭租户隔离后不带租户段。
     */
    @Test
    void shouldScopeSpringCacheKeysByTenant() {
        contextRunner.withPropertyValues(
                        "chaos.redis.key-prefix=order-service",
                        "chaos.redis.global-cache-names=sys_dict")
                .run(context -> {
                    RedisCacheManager.RedisCacheManagerBuilder builder = RedisCacheManager.builder(
                                    mock(RedisConnectionFactory.class))
                            .cacheDefaults(RedisCacheConfiguration.defaultCacheConfig());
                    context.getBean(RedisCacheManagerBuilderCustomizer.class).customize(builder);
                    RedisCacheConfiguration defaults = builder.cacheDefaults();

                    RequestContext.setTenantId("t1");
                    assertThat(defaults.getKeyPrefixFor("user")).isEqualTo("order-service:t:t1:user::");
                    assertThat(defaults.getKeyPrefixFor("sys_dict")).isEqualTo("order-service:sys_dict::");
                    RequestContext.setTenantId("t2");
                    assertThat(defaults.getKeyPrefixFor("user")).isEqualTo("order-service:t:t2:user::");
                    RequestContext.clear();
                    assertThat(defaults.getKeyPrefixFor("user")).isEqualTo("order-service:user::");
                });

        contextRunner.withPropertyValues(
                        "chaos.redis.key-prefix=order-service",
                        "chaos.redis.tenant-isolation-enabled=false")
                .run(context -> {
                    RedisCacheManager.RedisCacheManagerBuilder builder = RedisCacheManager.builder(
                                    mock(RedisConnectionFactory.class))
                            .cacheDefaults(RedisCacheConfiguration.defaultCacheConfig());
                    context.getBean(RedisCacheManagerBuilderCustomizer.class).customize(builder);
                    RequestContext.setTenantId("t1");
                    assertThat(builder.cacheDefaults().getKeyPrefixFor("user")).isEqualTo("order-service:user::");
                });
    }

    /**
     * 启用两级缓存开关后应装配 TwoLevelCacheManager、CacheAsideTemplate、RedisPushTicketStore 与声明式缓存切面。
     */
    @Test
    void shouldRegisterRedisJsonOperationsWithApplicationJsonMapper() {
        JsonMapper jsonMapper = JsonMapper.builder().build();
        contextRunner
                .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class))
                .withBean(JsonMapper.class, () -> jsonMapper)
                .withPropertyValues("chaos.redis.key-prefix=order-service")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RedisJsonOperations operations = context.getBean(RedisJsonOperations.class);
                    assertThat(operations.redisKey("iam:tenant:descriptor:t1"))
                            .as("默认 Bean 不加前缀，跨服务约定的 key 原样写入")
                            .isEqualTo("iam:tenant:descriptor:t1");
                    assertThat(operations.withKeyPrefix(context.getBean(RedisKeyPrefix.class)).redisKey("draft:1"))
                            .isEqualTo(RedisKeyPrefix.of("order-service").apply("draft:1"));
                });
    }

    @Test
    void shouldRegisterRedisJsonOperationsFromExistingStringRedisTemplate() {
        org.springframework.data.redis.core.StringRedisTemplate template =
                mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        contextRunner
                .withBean(org.springframework.data.redis.core.StringRedisTemplate.class, () -> template)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(RedisJsonOperations.class);
                });
    }

    @Test
    void shouldNotRegisterRedisJsonOperationsWithoutRedis() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(RedisJsonOperations.class));
    }

    @Test
    void shouldRegisterTwoLevelCacheManagerAndTemplateWhenEnabled() {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);
        org.mockito.Mockito.when(connectionFactory.getConnection()).thenReturn(connection);
        org.mockito.Mockito.doAnswer(invocation -> {
            org.springframework.data.redis.connection.MessageListener listener = invocation.getArgument(0);
            byte[] channel = invocation.getArgument(1);
            if (listener instanceof org.springframework.data.redis.connection.SubscriptionListener subListener) {
                subListener.onChannelSubscribed(channel, 1L);
            }
            return null;
        }).when(connection).subscribe(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        contextRunner
                .withBean(RedisConnectionFactory.class, () -> connectionFactory)
                .withPropertyValues(
                        "chaos.redis.key-prefix=order-service",
                        "chaos.redis.two-level-cache.enabled=true",
                        "chaos.redis.two-level-cache.l1-max-size=500",
                        "chaos.redis.two-level-cache.l1-ttl=2m",
                        "chaos.redis.two-level-cache.l2-ttl=15m",
                        "chaos.redis.two-level-cache.null-value-ttl=20s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(CacheManager.class);
                    assertThat(context.getBean(CacheManager.class)).isInstanceOf(TwoLevelCacheManager.class);
                    assertThat(context).hasSingleBean(CacheAsideTemplate.class);
                    assertThat(context).hasSingleBean(CacheAspectSupport.class);
                    assertThat(context).hasSingleBean(PushTicketStore.class);
                    assertThat(context.getBean(PushTicketStore.class)).isInstanceOf(RedisPushTicketStore.class);
                    assertThat(context.getBean(ChaosRedisProperties.class)
                            .getTwoLevelCache()
                            .getNullValueTtl())
                            .isEqualTo(Duration.ofSeconds(20));
                    assertThat(context).hasBean("chaosTwoLevelCacheInvalidationListenerContainer");
                    assertThat(context.getBean("chaosTwoLevelCacheInvalidationListenerContainer"))
                            .isInstanceOf(OrderedRedisMessageListenerContainer.class);
                });

        // 空值占位 TTL 应独立于正常值 L2 TTL
        assertThat(ChaosRedisAutoConfiguration.TwoLevelCacheConfiguration.resolveEntryTtl(
                null, Duration.ofMinutes(30), Duration.ofSeconds(30), 0.0))
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(ChaosRedisAutoConfiguration.TwoLevelCacheConfiguration.resolveEntryTtl(
                NullValue.INSTANCE, Duration.ofMinutes(30), Duration.ofSeconds(30), 0.0))
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(ChaosRedisAutoConfiguration.TwoLevelCacheConfiguration.resolveEntryTtl(
                "value", Duration.ofMinutes(30), Duration.ofSeconds(30), 0.0))
                .isEqualTo(Duration.ofMinutes(30));
    }

    /**
     * Pub/Sub 监听容器必须使用单线程有界执行器（按序投递、不随消息量新建线程），并随上下文关闭。
     */
    @Test
    void listenerContainersShouldUseOrderedBoundedExecutorShutDownWithContext() {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        RedisConnection connection = mock(RedisConnection.class);
        org.mockito.Mockito.when(connectionFactory.getConnection()).thenReturn(connection);
        org.mockito.Mockito.doAnswer(invocation -> {
            org.springframework.data.redis.connection.MessageListener listener = invocation.getArgument(0);
            byte[] channel = invocation.getArgument(1);
            if (listener instanceof org.springframework.data.redis.connection.SubscriptionListener subListener) {
                subListener.onChannelSubscribed(channel, 1L);
            }
            return null;
        }).when(connection).subscribe(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        List<ThreadPoolExecutor> executors = new ArrayList<>();
        contextRunner
                .withBean(RedisConnectionFactory.class, () -> connectionFactory)
                .withPropertyValues(
                        "chaos.redis.two-level-cache.enabled=true",
                        "chaos.web.push.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    for (String name : List.of(
                            "chaosPushListenerContainer", "chaosTwoLevelCacheInvalidationListenerContainer")) {
                        assertThat(context.getBean(name)).isInstanceOf(OrderedRedisMessageListenerContainer.class);
                        ThreadPoolExecutor executor = context.getBean(name, OrderedRedisMessageListenerContainer.class)
                                .getDispatchExecutor();
                        assertThat(executor.getMaximumPoolSize()).isEqualTo(1);
                        // 容器启动时可能已有订阅任务在排队，按总容量判断
                        assertThat(executor.getQueue().remainingCapacity() + executor.getQueue().size())
                                .isEqualTo(OrderedRedisMessageListenerContainer.DEFAULT_QUEUE_CAPACITY);
                        executors.add(executor);
                    }
                });
        assertThat(executors).hasSize(2).allMatch(ThreadPoolExecutor::isShutdown);
    }

    /**
     * 启用两级缓存时无需应用手写 @EnableCaching 即可驱动 @Cacheable 声明式缓存。
     */
    @Test
    void shouldAutoEnableDeclarativeCacheableWithoutManualEnableCaching() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AopAutoConfiguration.class,
                        ChaosRedisCacheAsideAutoConfiguration.class))
                .withUserConfiguration(DeclarativeCacheServiceConfiguration.class)
                .withPropertyValues("chaos.redis.two-level-cache.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SampleCachedReader reader = context.getBean(SampleCachedReader.class);
                    assertThat(reader.find("k1")).isEqualTo("val:k1:1");
                    assertThat(reader.find("k1")).isEqualTo("val:k1:1");
                });
    }

    /**
     * 关闭 broadcast-invalidation 时不装配 Pub/Sub 监听容器。
     */
    @Test
    void shouldAllowDisablingTwoLevelCacheBroadcastInvalidation() {
        contextRunner
                .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class))
                .withPropertyValues(
                        "chaos.redis.two-level-cache.enabled=true",
                        "chaos.redis.two-level-cache.broadcast-invalidation=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TwoLevelCacheManager.class);
                    assertThat(context).doesNotHaveBean("chaosTwoLevelCacheInvalidationListenerContainer");
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class DeclarativeCacheServiceConfiguration {

        @Bean
        CacheManager cacheManager() {
            return new TwoLevelCacheManager(
                    new ConcurrentMapCacheManager("samples"), 100, Duration.ofMinutes(5), true, true);
        }

        @Bean
        SampleCachedReader sampleCachedReader() {
            return new SampleCachedReader();
        }
    }

    static class SampleCachedReader {

        private final AtomicInteger counter = new AtomicInteger();

        @Cacheable(cacheNames = "samples")
        public String find(String id) {
            return "val:" + id + ":" + counter.incrementAndGet();
        }
    }
}
