package com.chaos.autoconfigure.redis;

import com.chaos.redis.cache.CacheAsideTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheAspectSupport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 显式 {@link CacheAsideTemplate} 与声明式 {@code @Cacheable} 自动装配，必须在
 * {@link ChaosRedisAutoConfiguration} 与 Spring Boot {@code CacheAutoConfiguration} 之后执行，
 * 以便复用两级缓存或默认 {@link CacheManager}。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        after = ChaosRedisAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration")
@ConditionalOnClass(CacheAsideTemplate.class)
public class ChaosRedisCacheAsideAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(CacheManager.class)
    static class CacheAsideConfiguration {

        /**
         * 基于容器中已有的 {@link CacheManager} 注册 Cache-Aside 读写模板。
         *
         * @param cacheManager 缓存管理器
         * @return Cache-Aside 模板
         */
        @Bean
        @ConditionalOnBean(CacheManager.class)
        @ConditionalOnMissingBean
        public CacheAsideTemplate cacheAsideTemplate(CacheManager cacheManager) {
            return new CacheAsideTemplate(cacheManager);
        }
    }

    /**
     * 启用 {@code chaos.redis.two-level-cache.enabled=true} 且容器尚未开启缓存切面时，自动启用 {@link EnableCaching}。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(
            value = {CacheManager.class, EnableCaching.class, CacheAspectSupport.class},
            name = "org.springframework.aop.Advisor")
    @ConditionalOnBean(CacheManager.class)
    @ConditionalOnMissingBean(CacheAspectSupport.class)
    @ConditionalOnProperty(prefix = "chaos.redis.two-level-cache", name = "enabled", havingValue = "true")
    @EnableCaching
    static class DeclarativeCachingConfiguration {
    }
}
