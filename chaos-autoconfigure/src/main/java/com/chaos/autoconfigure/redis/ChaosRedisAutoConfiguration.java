package com.chaos.autoconfigure.redis;

import com.chaos.autoconfigure.security.redis.ChaosSecurityRedisAutoConfiguration;
import com.chaos.autoconfigure.support.StorageJson;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.push.PushRelay;
import com.chaos.core.push.PushTicketStore;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.redis.batch.RedisBatchOperations;
import com.chaos.redis.bloom.BloomFilterTemplate;
import com.chaos.redis.cache.RedisTwoLevelCacheInvalidationBridge;
import com.chaos.redis.cache.TwoLevelCacheManager;
import com.chaos.redis.delay.DelayQueueTemplate;
import com.chaos.redis.idempotent.RedissonIdempotentRecordStore;
import com.chaos.redis.idempotent.RedissonIdempotentRepository;
import com.chaos.redis.json.RedisJsonOperations;
import com.chaos.redis.key.CacheKeyStrategy;
import com.chaos.redis.key.DefaultCacheKeyStrategy;
import com.chaos.redis.key.PrefixedCacheKeyStrategy;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.key.TenantAwareCacheKeyStrategy;
import com.chaos.redis.listener.OrderedRedisMessageListenerContainer;
import com.chaos.redis.lock.RedissonDistributedLock;
import com.chaos.redis.lua.LuaScriptExecutor;
import com.chaos.redis.push.RedisPushRelay;
import com.chaos.redis.push.RedisPushTicketStore;
import com.chaos.redis.ratelimit.RedissonRateLimiter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import java.time.Clock;
import java.time.Duration;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NullValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.cache.CacheKeyPrefix;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Redis starter 自动装配。
 *
 * <p>必须先于 Web 与 Gateway 自动装配执行：否则它们的 {@code @ConditionalOnMissingBean} 会先注册内存限流器、内存幂等存储与内存 SSE 票据存储。
 * JWT 黑名单等安全领域的 Redis 实现不在这里装配，见 {@link ChaosSecurityRedisAutoConfiguration}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = {
                "org.redisson.spring.starter.RedissonAutoConfigurationV4",
                "org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration"
        },
        beforeName = {
                "org.springframework.boot.cache.autoconfigure.CacheAutoConfiguration",
                "com.chaos.autoconfigure.web.ChaosWebAutoConfiguration",
                "com.chaos.autoconfigure.gateway.ChaosGatewayAutoConfiguration"
        })
@ConditionalOnClass(value = RedissonClient.class, name = "com.chaos.redis.lock.RedissonDistributedLock")
@EnableConfigurationProperties(ChaosRedisProperties.class)
public class ChaosRedisAutoConfiguration {

    /**
     * 注册 Redis key 前缀。
     */
    @Bean
    @ConditionalOnMissingBean
    public RedisKeyPrefix redisKeyPrefix(ChaosRedisProperties properties) {
        return RedisKeyPrefix.of(properties.getKeyPrefix());
    }

    /**
     * 注册默认缓存 key 策略，默认启用租户感知与全局命名空间白名单并自动叠加应用级 key 前缀。
     */
    @Bean
    @ConditionalOnMissingBean
    public CacheKeyStrategy cacheKeyStrategy(RedisKeyPrefix redisKeyPrefix, ChaosRedisProperties properties) {
        if (properties.isTenantIsolationEnabled()) {
            return new TenantAwareCacheKeyStrategy(redisKeyPrefix, properties.getGlobalCacheNames());
        }
        return new PrefixedCacheKeyStrategy(new DefaultCacheKeyStrategy(), redisKeyPrefix);
    }

    /**
     * 统一普通 RedisTemplate 的 key/value 序列化策略。
     */
    @Bean(name = "chaosRedisTemplateSerializationPostProcessor")
    @ConditionalOnClass(name = "org.springframework.data.redis.core.RedisTemplate")
    @ConditionalOnMissingBean(name = "chaosRedisTemplateSerializationPostProcessor")
    public static BeanPostProcessor chaosRedisTemplateSerializationPostProcessor(Environment environment) {
        return RedisSerializationSupport.postProcessor(environment);
    }

    /**
     * 注册 Redisson 分布式锁。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public DistributedLock distributedLock(
            RedissonClient redissonClient,
            RedisKeyPrefix redisKeyPrefix,
            ObjectProvider<ChaosMetrics> metricsProvider) {
        return new RedissonDistributedLock(redissonClient, redisKeyPrefix, metricsProvider.getIfAvailable());
    }

    /**
     * 注册基于 Redisson Pipeline 的批量操作组件。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public RedisBatchOperations redisBatchOperations(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new RedisBatchOperations(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册 Redis 幂等存储。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public IdempotentRepository idempotentRepository(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new RedissonIdempotentRepository(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册 Redis 幂等响应快照存储。
     *
     * <p>不按 {@code chaos.web.idempotent.replay.enabled} 做条件：Redis 实现不占本地资源，
     * 而且 chaos-redis 不应该知道 chaos-web 的配置项。是否真的读写快照由 Web 层的开关决定。</p>
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public IdempotentRecordStore idempotentRecordStore(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new RedissonIdempotentRecordStore(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册 Redis 集群限流器。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public RateLimiter rateLimiter(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new RedissonRateLimiter(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册布隆过滤器模板。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public BloomFilterTemplate bloomFilterTemplate(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new BloomFilterTemplate(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册延迟队列模板。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public DelayQueueTemplate delayQueueTemplate(RedissonClient redissonClient, RedisKeyPrefix redisKeyPrefix) {
        return new DelayQueueTemplate(redissonClient, redisKeyPrefix);
    }

    /**
     * 注册 Lua 脚本执行器。
     */
    @Bean
    @ConditionalOnBean(RedissonClient.class)
    @ConditionalOnMissingBean
    public LuaScriptExecutor luaScriptExecutor(RedissonClient redissonClient) {
        return new LuaScriptExecutor(redissonClient);
    }

    /**
     * 将 {@code chaos.redis.key-prefix} 同步应用到 Spring Cache {@link RedisCacheManager} 默认前缀。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            CacheManager.class,
            RedisCacheManager.class,
            RedisCacheManagerBuilderCustomizer.class,
            org.springframework.data.redis.cache.RedisCacheConfiguration.class
    })
    static class RedisCachePrefixConfiguration {

        /**
         * 为 Spring Cache 的 {@code RedisCacheManager} 统一追加应用级 Key 前缀与租户段。
         *
         * <p>未开启两级缓存时 {@code @Cacheable} 走的就是这个缓存管理器。{@code chaos.redis.tenant-isolation-enabled=true}
         * （默认）时 key 为 {@code <prefix>t:<tenantId>:<cacheName>::<key>}，与两级缓存、{@code CacheKeyStrategy}
         * 的租户段一致；没有租户上下文或缓存名在 {@code chaos.redis.global-cache-names} 中时保持
         * {@code <prefix><cacheName>::<key>}。此前这里不带租户段，租户内唯一的 key 会被其他租户读到。</p>
         *
         * @param redisKeyPrefix 应用级 Redis Key 前缀
         * @param properties {@code chaos.redis.*} 配置
         * @return 缓存管理器构建定制器
         */
        @Bean(name = "chaosRedisCachePrefixCustomizer")
        @ConditionalOnMissingBean(name = "chaosRedisCachePrefixCustomizer")
        public RedisCacheManagerBuilderCustomizer chaosRedisCachePrefixCustomizer(
                RedisKeyPrefix redisKeyPrefix, ChaosRedisProperties properties) {
            return builder -> {
                String prefix = redisKeyPrefix.value();
                boolean tenantIsolated = properties.isTenantIsolationEnabled();
                if (prefix.isEmpty() && !tenantIsolated) {
                    return;
                }
                org.springframework.data.redis.cache.RedisCacheConfiguration defaults = builder.cacheDefaults();
                if (defaults == null || !defaults.usePrefix()) {
                    return;
                }
                CacheKeyPrefix delegate = defaults.getKeyPrefix();
                java.util.Set<String> globalCacheNames = properties.getGlobalCacheNames().stream()
                        .filter(name -> name != null && !name.isBlank())
                        .map(String::trim)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
                // CacheKeyPrefix 在每次读写时求值，所以租户段取的是调用线程当前的租户。
                builder.cacheDefaults(defaults.computePrefixWith(cacheName -> {
                    String base = delegate.compute(cacheName);
                    String scoped = tenantIsolated && !globalCacheNames.contains(cacheName)
                            ? tenantSegment() + base
                            : base;
                    return prefix.isEmpty() || base.startsWith(prefix) ? scoped : prefix + scoped;
                }));
            };
        }

        private static String tenantSegment() {
            String tenantId = com.chaos.core.context.RequestContext.tenantId();
            return tenantId == null || tenantId.isBlank()
                    ? ""
                    : "t:" + com.chaos.redis.key.TenantAwareCacheKeyStrategy.escapeTenantId(tenantId.trim()) + ":";
        }
    }

    /**
     * 启用 {@code chaos.redis.two-level-cache.enabled=true} 且存在 Caffeine 时装配两级缓存管理器。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            CacheManager.class,
            com.github.benmanes.caffeine.cache.Caffeine.class,
            RedisCacheManager.class,
            RedisConnectionFactory.class,
            org.springframework.data.redis.cache.RedisCacheConfiguration.class,
            TwoLevelCacheManager.class
    })
    @ConditionalOnProperty(prefix = "chaos.redis.two-level-cache", name = "enabled", havingValue = "true")
    static class TwoLevelCacheConfiguration {

        /**
         * 注册 Caffeine L1 + Redis L2 两级缓存管理器。
         *
         * <p>L2 正常条目按 {@code l2-ttl} + 抖动过期，空值占位按独立短 {@code null-value-ttl} + 抖动过期；
         * L1 与 L2 同时按 {@code tenant-isolation-enabled} 与 {@code global-cache-names} 隔离多租户缓存数据。</p>
         *
         * @param connectionFactory Redis 连接工厂
         * @param redisKeyPrefix 应用级 Redis Key 前缀
         * @param properties {@code chaos.redis.*} 配置
         * @param metricsProvider 指标记录器提供方
         * @return 两级缓存管理器
         */
        @Bean
        @ConditionalOnBean(RedisConnectionFactory.class)
        @ConditionalOnMissingBean(CacheManager.class)
        public TwoLevelCacheManager cacheManager(
                RedisConnectionFactory connectionFactory,
                RedisKeyPrefix redisKeyPrefix,
                ChaosRedisProperties properties,
                ObjectProvider<ChaosMetrics> metricsProvider) {
            ChaosRedisProperties.TwoLevelCache twoLevel = properties.getTwoLevelCache();
            Duration baseTtl = twoLevel.getL2Ttl();
            Duration nullTtl = twoLevel.getNullValueTtl();
            double jitter = twoLevel.getL2TtlJitterFactor();
            org.springframework.data.redis.cache.RedisCacheConfiguration redisConfig =
                    org.springframework.data.redis.cache.RedisCacheConfiguration.defaultCacheConfig()
                            .serializeValuesWith(
                                    org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair
                                            .fromSerializer(RedisSerializationSupport.defaultBusinessValueSerializer(
                                                    properties.getSerializer().getAllowedPackages())))
                            .entryTtl((key, value) -> resolveEntryTtl(value, baseTtl, nullTtl, jitter));
            if (!twoLevel.isCacheNullValues()) {
                redisConfig = redisConfig.disableCachingNullValues();
            }
            String prefix = redisKeyPrefix.value();
            if (!prefix.isEmpty()) {
                CacheKeyPrefix base = redisConfig.getKeyPrefix();
                redisConfig = redisConfig.computePrefixWith(cacheName -> prefix + base.compute(cacheName));
            }
            RedisCacheManager l2 = RedisCacheManager.builder(
                            org.springframework.data.redis.cache.RedisCacheWriter.nonLockingRedisCacheWriter(
                                    connectionFactory,
                                    org.springframework.data.redis.cache.BatchStrategies.scan(500)))
                    .cacheDefaults(redisConfig)
                    .build();
            l2.initializeCaches();
            return new TwoLevelCacheManager(
                    l2,
                    twoLevel.getL1MaxSize(),
                    twoLevel.getL1Ttl(),
                    nullTtl,
                    twoLevel.isCacheNullValues(),
                    twoLevel.isSingleFlight(),
                    properties.isTenantIsolationEnabled(),
                    properties.getGlobalCacheNames(),
                    null,
                    null,
                    metricsProvider.getIfAvailable());
        }

        /**
         * 为两级缓存配置跨实例 Redis Pub/Sub 主动失效同步，降低多实例场景下的 L1 本地缓存陈旧窗口。
         */
        @Bean(name = "chaosTwoLevelCacheInvalidationListenerContainer")
        @ConditionalOnBean({TwoLevelCacheManager.class, RedisConnectionFactory.class})
        @ConditionalOnClass({StringRedisTemplate.class, RedisMessageListenerContainer.class, ChannelTopic.class})
        @ConditionalOnProperty(
                prefix = "chaos.redis.two-level-cache",
                name = "broadcast-invalidation",
                havingValue = "true",
                matchIfMissing = true)
        @ConditionalOnMissingBean(name = "chaosTwoLevelCacheInvalidationListenerContainer")
        public RedisMessageListenerContainer chaosTwoLevelCacheInvalidationListenerContainer(
                RedisConnectionFactory connectionFactory,
                ObjectProvider<StringRedisTemplate> stringRedisTemplateProvider,
                TwoLevelCacheManager twoLevelCacheManager,
                RedisKeyPrefix redisKeyPrefix,
                ChaosRedisProperties properties) {
            StringRedisTemplate template = stringRedisTemplateProvider.getIfAvailable(() -> {
                StringRedisTemplate created = new StringRedisTemplate(connectionFactory);
                created.afterPropertiesSet();
                return created;
            });
            String rawTopic = properties.getTwoLevelCache().getInvalidationTopic();
            String resolvedTopic = redisKeyPrefix.apply(rawTopic);
            RedisTwoLevelCacheInvalidationBridge bridge = new RedisTwoLevelCacheInvalidationBridge(
                    template, resolvedTopic, twoLevelCacheManager::handleInvalidation,
                    twoLevelCacheManager::clearLocalCaches);
            twoLevelCacheManager.setInvalidator(bridge);
            // 单线程有界执行器：避免默认 SimpleAsyncTaskExecutor 每条消息一个线程，并保证失效消息按序处理。
            OrderedRedisMessageListenerContainer container =
                    new OrderedRedisMessageListenerContainer("chaos-cache-invalidation-");
            // 失效消息积压到被丢弃时，本地 L1 可能留着已被其他实例改掉的值，整体清空兜底。
            container.setDropListener(twoLevelCacheManager::clearLocalCaches);
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(bridge, ChannelTopic.of(resolvedTopic));
            return container;
        }

        static Duration resolveEntryTtl(
                Object value,
                Duration baseTtl,
                Duration nullValueTtl,
                double jitterFactor) {
            boolean nullPlaceholder = value == null || value instanceof NullValue;
            Duration target = nullPlaceholder ? nullValueTtl : baseTtl;
            return applyJitter(target, jitterFactor);
        }

        private static Duration applyJitter(Duration baseTtl, double jitterFactor) {
            if (baseTtl == null || baseTtl.isZero() || baseTtl.isNegative() || jitterFactor <= 0.0) {
                return baseTtl == null ? Duration.ofMinutes(30) : baseTtl;
            }
            long millis = baseTtl.toMillis();
            double factor = 1.0 + java.util.concurrent.ThreadLocalRandom.current()
                    .nextDouble(-jitterFactor, jitterFactor);
            return Duration.ofMillis(Math.max(100L, Math.round(millis * factor)));
        }
    }

    /**
     * 多实例 SSE 一次性连接票据 Redis 存储：优先于 {@code ChaosWebAutoConfiguration} 默认内存实现注册。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            RedisConnectionFactory.class,
            StringRedisTemplate.class,
            RedisPushTicketStore.class,
            PushTicketStore.class
    })
    static class PushTicketRedisConfiguration {

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnBean(StringRedisTemplate.class)
        static class TemplateBackedConfiguration {

            @Bean
            @ConditionalOnMissingBean(PushTicketStore.class)
            PushTicketStore redisPushTicketStoreFromTemplate(
                    StringRedisTemplate stringRedisTemplate,
                    RedisKeyPrefix redisKeyPrefix,
                    ObjectProvider<Clock> clockProvider) {
                return new RedisPushTicketStore(
                        stringRedisTemplate,
                        redisKeyPrefix,
                        clockProvider.getIfAvailable(Clock::systemUTC));
            }
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnBean(RedisConnectionFactory.class)
        static class ConnectionFactoryBackedConfiguration {

            @Bean
            @ConditionalOnMissingBean(PushTicketStore.class)
            PushTicketStore pushTicketStore(
                    RedisConnectionFactory connectionFactory,
                    ObjectProvider<StringRedisTemplate> stringRedisTemplateProvider,
                    RedisKeyPrefix redisKeyPrefix,
                    ObjectProvider<Clock> clockProvider) {
                StringRedisTemplate template = stringRedisTemplateProvider.getIfAvailable(() -> {
                    StringRedisTemplate created = new StringRedisTemplate(connectionFactory);
                    created.afterPropertiesSet();
                    return created;
                });
                return new RedisPushTicketStore(
                        template,
                        redisKeyPrefix,
                        clockProvider.getIfAvailable(Clock::systemUTC));
            }
        }
    }

    /**
     * 以 JSON 存取对象的 Redis 键值操作 {@link RedisJsonOperations}：使用应用的 {@link JsonMapper} 配置并按原值写入，默认不加 key 前缀
     * （跨服务约定的 key 必须原样写入），服务内部 key 用 {@code withKeyPrefix(redisKeyPrefix)} 加前缀。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RedisConnectionFactory.class, StringRedisTemplate.class, JsonMapper.class,
            RedisJsonOperations.class})
    static class JsonOperationsConfiguration {

        /**
         * 按 {@code chaos.redis.json.*} 给默认 Bean 加上 key 前缀与租户段；两项默认关闭，key 原样写入。
         */
        static RedisJsonOperations applyJsonKeyRules(
                RedisJsonOperations operations,
                ChaosRedisProperties properties,
                ObjectProvider<RedisKeyPrefix> redisKeyPrefix) {
            RedisJsonOperations result = operations;
            if (properties.getJson().isKeyPrefixEnabled()) {
                result = result.withKeyPrefix(redisKeyPrefix.getIfAvailable(
                        () -> RedisKeyPrefix.of(properties.getKeyPrefix())));
            }
            return properties.getJson().isTenantScoped() ? result.withTenantScope() : result;
        }

        /**
         * 容器中已有 {@link StringRedisTemplate}（包括测试里替换的 Mock）时直接使用它。
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnBean(StringRedisTemplate.class)
        static class TemplateBackedConfiguration {

            @Bean
            @ConditionalOnMissingBean
            RedisJsonOperations redisJsonOperationsFromTemplate(
                    StringRedisTemplate stringRedisTemplate, ObjectProvider<JsonMapper> jsonMapperProvider,
                    ChaosRedisProperties properties, ObjectProvider<RedisKeyPrefix> redisKeyPrefix) {
                return applyJsonKeyRules(
                        new RedisJsonOperations(stringRedisTemplate, StorageJson.mapper(jsonMapperProvider)),
                        properties, redisKeyPrefix);
            }
        }

        /**
         * 只有连接工厂时创建专用的 {@link StringRedisTemplate}。
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnBean(RedisConnectionFactory.class)
        static class ConnectionFactoryBackedConfiguration {

            @Bean
            @ConditionalOnMissingBean
            RedisJsonOperations redisJsonOperations(
                    RedisConnectionFactory connectionFactory, ObjectProvider<JsonMapper> jsonMapperProvider,
                    ChaosRedisProperties properties, ObjectProvider<RedisKeyPrefix> redisKeyPrefix) {
                StringRedisTemplate template = new StringRedisTemplate(connectionFactory);
                template.afterPropertiesSet();
                return applyJsonKeyRules(
                        new RedisJsonOperations(template, StorageJson.mapper(jsonMapperProvider)),
                        properties, redisKeyPrefix);
            }
        }
    }

    /**
     * 多实例 SSE 推送转发：{@code chaos.web.push.enabled=true} 时用 Redis Pub/Sub 把消息转发到所有实例。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RedisMessageListenerContainer.class, RedisPushRelay.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.web.push", name = "enabled", havingValue = "true")
    static class PushRelayConfiguration {

        @Bean
        @ConditionalOnBean(RedisConnectionFactory.class)
        @ConditionalOnMissingBean(PushRelay.class)
        RedisPushRelay redisPushRelay(RedisConnectionFactory connectionFactory,
                ObjectProvider<StringRedisTemplate> stringRedisTemplate, ObjectProvider<ObjectMapper> objectMapper,
                RedisKeyPrefix redisKeyPrefix) {
            StringRedisTemplate template = stringRedisTemplate.getIfAvailable(() -> {
                StringRedisTemplate created = new StringRedisTemplate(connectionFactory);
                created.afterPropertiesSet();
                return created;
            });
            return new RedisPushRelay(template, redisKeyPrefix.apply("chaos:push"),
                    objectMapper.getIfAvailable(ObjectMapper::new));
        }

        @Bean(name = "chaosPushListenerContainer")
        @ConditionalOnBean(RedisPushRelay.class)
        RedisMessageListenerContainer chaosPushListenerContainer(RedisConnectionFactory connectionFactory,
                RedisPushRelay redisPushRelay) {
            // 单线程有界执行器：同一用户的推送消息按到达顺序投递给 SSE 连接，线程数不随消息量增长。
            RedisMessageListenerContainer container = new OrderedRedisMessageListenerContainer("chaos-push-relay-");
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(redisPushRelay, ChannelTopic.of(redisPushRelay.channel()));
            return container;
        }
    }
}
