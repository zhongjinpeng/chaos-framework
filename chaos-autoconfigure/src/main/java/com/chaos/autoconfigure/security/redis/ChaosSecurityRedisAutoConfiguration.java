package com.chaos.autoconfigure.security.redis;

import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.security.api.access.AuthorizationPolicyJsonCodec;
import com.chaos.security.api.access.AuthorizationPolicySource;
import com.chaos.security.api.access.CachingAuthorizationPolicySource;
import com.chaos.security.api.access.CompositeAuthorizationPolicy;
import com.chaos.security.api.signature.ApiCredentialProvider;
import com.chaos.security.api.signature.NonceStore;
import com.chaos.security.api.signature.StaticApiCredentialProvider;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.config.ChaosSecurityProperties;
import com.chaos.security.redis.access.RedisAuthorizationPolicySource;
import com.chaos.security.redis.signature.RedisApiCredentialProvider;
import com.chaos.security.redis.signature.RedisNonceStore;
import com.chaos.security.redis.token.RedisJwtRevocationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 安全领域 Redis 实现装配：JWT 黑名单、动态 ABAC 策略源、Nonce 防重放与开放 API 动态凭据提供器。
 *
 * <p>实现类位于 chaos-security-redis，本类只负责装配。条件：classpath 同时存在 chaos-security-redis
 * （由 security / gateway starter 带入）与 Spring Data Redis（由 chaos-redis-starter 带入），且容器中已有
 * {@link StringRedisTemplate}。资源服务器、网关与授权服务器因此共用同一个 {@link RedisJwtRevocationService}，
 * 保证授权服务器写入的撤销记录对另外两方可见。</p>
 *
 * <p>必须先于安全、授权服务器和网关自动装配执行，否则它们的 {@code @ConditionalOnMissingBean} 会先注册
 * {@code NoopJwtRevocationService}；同时必须晚于 Redis 连接相关自动装配，才能看到 {@link StringRedisTemplate}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(
        afterName = {
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
                "org.redisson.spring.starter.RedissonAutoConfigurationV2"
        },
        beforeName = {
                "com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration",
                "com.chaos.autoconfigure.authorization.ChaosAuthorizationAutoConfiguration",
                "com.chaos.autoconfigure.gateway.ChaosGatewayAutoConfiguration"
        })
@ConditionalOnClass({RedisJwtRevocationService.class, StringRedisTemplate.class})
public class ChaosSecurityRedisAutoConfiguration {

    /**
     * 注册 Redis JWT 黑名单撤销服务。
     */
    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean(JwtRevocationService.class)
    public JwtRevocationService jwtRevocationService(StringRedisTemplate stringRedisTemplate) {
        return new RedisJwtRevocationService(stringRedisTemplate);
    }

    /**
     * 注册 Redis nonce 存储，供资源服务器与网关的开放 API 签名校验防重放（多实例共享）。
     */
    @Bean
    @ConditionalOnBean(StringRedisTemplate.class)
    @ConditionalOnMissingBean(NonceStore.class)
    public NonceStore redisNonceStore(StringRedisTemplate stringRedisTemplate) {
        return new RedisNonceStore(stringRedisTemplate);
    }

    /**
     * Redis 动态策略来源。
     *
     * <p>单独放在嵌套配置里：本类同时被网关和授权服务器使用，它们的 classpath 上没有 chaos-security，
     * 因此引用 {@link ChaosSecurityProperties} 的 Bean 方法必须先确认该类存在。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ChaosSecurityProperties.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.security.access", name = "policy-source", havingValue = "redis")
    @EnableConfigurationProperties(ChaosSecurityProperties.class)
    public static class AccessPolicySourceConfiguration {

        private static final Logger log = LoggerFactory.getLogger(AccessPolicySourceConfiguration.class);

        /**
         * 注册带本地缓存的 Redis 策略来源。
         *
         * <p>拉取失败时保留上一份快照并打告警日志：策略是拒绝规则的载体，让它因为一次网络抖动而清空，
         * 等于悄悄放行。</p>
         */
        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(AuthorizationPolicySource.class)
        public CachingAuthorizationPolicySource redisAuthorizationPolicySource(
                StringRedisTemplate stringRedisTemplate,
                ChaosSecurityProperties properties) {
            ChaosSecurityProperties.Access access = properties.getAccess();
            RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(
                    stringRedisTemplate,
                    access.getPolicyRedisKey(),
                    new AuthorizationPolicyJsonCodec(),
                    snapshotPath(access.getPolicySnapshotPath()));
            return new CachingAuthorizationPolicySource(
                    source,
                    access.getPolicyCacheTtl(),
                    failure -> log.warn(
                            "读取 Redis 授权策略失败（key={}），拒绝延长过期快照寿命并按 fail-closed 向上传播异常：{}",
                            source.key(),
                            failure.getMessage()));
        }

        /**
         * 把动态策略接入顶层策略列表。
         */
        @Bean
        @ConditionalOnBean(AuthorizationPolicySource.class)
        @ConditionalOnMissingBean(name = "chaosRedisAccessPolicy")
        public CompositeAuthorizationPolicy chaosRedisAccessPolicy(
                AuthorizationPolicySource authorizationPolicySource,
                ChaosSecurityProperties properties) {
            return new CompositeAuthorizationPolicy(
                    "chaos-redis-access",
                    authorizationPolicySource,
                    properties.getAccess().getCombiningAlgorithm());
        }
    }

    /**
     * 面向 API 网关的 Redis 动态策略来源装配。
     *
     * <p>网关仅依赖 {@code chaos-security-api}，其类路径不含 {@code ChaosSecurityProperties}，
     * 因此单独检查 {@link ChaosGatewayProperties} 并按 {@code chaos.gateway.access.policy-source=redis} 激活；
     * 注册后的 {@link CachingAuthorizationPolicySource} 会被 {@code ChaosGatewayAutoConfiguration} 的
     * {@code gatewayAuthorizationManager} 自动消费。</p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ChaosGatewayProperties.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.gateway.access", name = "policy-source", havingValue = "redis")
    @EnableConfigurationProperties(ChaosGatewayProperties.class)
    public static class GatewayAccessPolicySourceConfiguration {

        private static final Logger log = LoggerFactory.getLogger(GatewayAccessPolicySourceConfiguration.class);

        /**
         * 注册面向网关的带本地缓存 Redis 策略来源。
         */
        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(AuthorizationPolicySource.class)
        public CachingAuthorizationPolicySource gatewayRedisAuthorizationPolicySource(
                StringRedisTemplate stringRedisTemplate,
                ChaosGatewayProperties properties) {
            ChaosGatewayProperties.Access access = properties.getAccess();
            RedisAuthorizationPolicySource source = new RedisAuthorizationPolicySource(
                    stringRedisTemplate,
                    access.getPolicyRedisKey(),
                    new AuthorizationPolicyJsonCodec(),
                    snapshotPath(access.getPolicySnapshotPath()));
            return new CachingAuthorizationPolicySource(
                    source,
                    access.getPolicyCacheTtl(),
                    failure -> log.warn(
                            "读取网关 Redis 授权策略失败（key={}），拒绝延长过期快照寿命并按 fail-closed 向上传播异常：{}",
                            source.key(),
                            failure.getMessage()));
        }
    }

    /**
     * 面向资源服务器的开放 API Redis 动态凭据提供器装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({ChaosSecurityProperties.class, RedisApiCredentialProvider.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.security.api-signature", name = "credential-source", havingValue = "redis")
    @EnableConfigurationProperties(ChaosSecurityProperties.class)
    public static class ApiSignatureCredentialConfiguration {

        /**
         * 注册从 Redis 动态读取开放 API 调用方凭据并以静态配置兜底的提供器。
         */
        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(ApiCredentialProvider.class)
        public RedisApiCredentialProvider redisApiCredentialProvider(
                StringRedisTemplate stringRedisTemplate,
                ChaosSecurityProperties properties,
                ObjectProvider<ObjectMapper> objectMapperProvider,
                Environment environment) {
            String keyPrefix = environment.getProperty(
                    "chaos.security.api-signature.credential-redis-key-prefix",
                    RedisApiCredentialProvider.DEFAULT_KEY_PREFIX);
            StaticApiCredentialProvider fallback = new StaticApiCredentialProvider(
                    properties.getApiSignature().toCredentials());
            return new RedisApiCredentialProvider(
                    stringRedisTemplate,
                    keyPrefix,
                    objectMapperProvider.getIfAvailable(ObjectMapper::new),
                    fallback);
        }
    }

    /**
     * 解析可选的授权策略本地快照路径，未配置时返回 {@code null}。
     */
    static Path snapshotPath(String configured) {
        return configured == null || configured.isBlank() ? null : Path.of(configured.trim());
    }
}
