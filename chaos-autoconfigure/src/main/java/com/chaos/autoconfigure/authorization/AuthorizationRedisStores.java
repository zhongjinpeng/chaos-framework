package com.chaos.autoconfigure.authorization;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.authorization.captcha.CaptchaStore;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.authorization.sms.SmsCodeStore;
import com.chaos.authorization.token.RefreshTokenTombstoneStore;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.security.redis.authorization.RedisAuthorizationKickoutService;
import com.chaos.security.redis.authorization.RedisAuthorizationSessionRegistry;
import com.chaos.security.redis.authorization.RedisCaptchaStore;
import com.chaos.security.redis.authorization.RedisJwkSource;
import com.chaos.security.redis.authorization.RedisLoginFailureLimiter;
import com.chaos.security.redis.authorization.RedisOAuth2AuthorizationConsentService;
import com.chaos.security.redis.authorization.RedisOAuth2AuthorizationService;
import com.chaos.security.redis.authorization.RedisRefreshTokenTombstoneStore;
import com.chaos.security.redis.authorization.RedisRegisteredClientRepository;
import com.chaos.security.redis.authorization.RedisSmsCodeStore;
import com.chaos.security.redis.token.RedisJwtRevocationService;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.ResolvableType;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.util.ClassUtils;

/**
 * 授权服务器 Redis 存储的创建入口。
 *
 * <p>spring-data-redis 与 chaos-security-redis 都是 chaos-autoconfigure 的可选依赖。所有引用 Redis 类型的代码
 * 集中在本类，{@link ChaosAuthorizationAutoConfiguration} 只在 {@link #isPresent(ClassLoader)} 为真时调用这里的方法；
 * JVM 按需解析方法调用，因此缺少 Redis 依赖的应用加载自动装配类时不会触发 {@code NoClassDefFoundError}。</p>
 *
 * <p>注意：自动装配的 {@code @Bean} 方法签名（包括 {@code ObjectProvider<RedisTemplate<...>>} 这样的泛型参数）
 * 会被 Spring 反射解析，不能直接出现可选类型。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class AuthorizationRedisStores {

    private AuthorizationRedisStores() {
    }

    static boolean isPresent(ClassLoader classLoader) {
        return ClassUtils.isPresent("org.springframework.data.redis.core.RedisTemplate", classLoader)
                && ClassUtils.isPresent("com.chaos.security.redis.authorization.RedisOAuth2AuthorizationService", classLoader);
    }

    static boolean hasStringRedisTemplate(BeanFactory beanFactory) {
        return beanFactory.getBeanProvider(StringRedisTemplate.class).getIfAvailable() != null;
    }

    static boolean hasObjectRedisTemplate(BeanFactory beanFactory) {
        return objectRedisTemplate(beanFactory) != null;
    }

    static LoginFailureLimiter loginFailureLimiter(BeanFactory beanFactory, ChaosAuthorizationProperties.LoginLock loginLock) {
        return new RedisLoginFailureLimiter(
                beanFactory.getBean(StringRedisTemplate.class),
                loginLock.getRedisKeyPrefix(),
                loginLock.getMaxFailures(),
                loginLock.getLockDuration()
        );
    }

    static CaptchaStore captchaStore(BeanFactory beanFactory, ChaosAuthorizationProperties properties) {
        StringRedisTemplate redisTemplate = beanFactory.getBeanProvider(StringRedisTemplate.class).getIfAvailable();
        if (redisTemplate == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器图形验证码缺少 StringRedisTemplate",
                    "Captcha requires a StringRedisTemplate bean（已启用 chaos.authorization.captcha.enabled=true）",
                    "引入 spring-boot-starter-data-redis（或 com.chaos:chaos-redis-starter）并配置 Redis 连接，或设置 chaos.authorization.captcha.enabled=false"));
        }
        return new RedisCaptchaStore(redisTemplate, properties.getCaptcha().getRedisKeyPrefix());
    }

    static RefreshTokenTombstoneStore refreshTokenTombstoneStore(
            BeanFactory beanFactory,
            ChaosAuthorizationProperties properties) {
        return new RedisRefreshTokenTombstoneStore(
                beanFactory.getBean(StringRedisTemplate.class),
                properties.getRefreshToken().getRedisKeyPrefix()
        );
    }

    static SmsCodeStore smsCodeStore(BeanFactory beanFactory, ChaosAuthorizationProperties properties) {
        return new RedisSmsCodeStore(
                beanFactory.getBean(StringRedisTemplate.class),
                properties.getSms().getRedisKeyPrefix()
        );
    }

    static JWKSource<SecurityContext> jwkSource(
            BeanFactory beanFactory,
            ChaosAuthorizationProperties properties,
            Supplier<JWKSet> initialJwkSetSupplier,
            List<JWK> previousPublicKeys) {
        StringRedisTemplate redisTemplate = beanFactory.getBeanProvider(StringRedisTemplate.class).getIfAvailable();
        if (redisTemplate == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器 Redis JWK 模式缺少 StringRedisTemplate",
                    "Redis JWK store mode requires a StringRedisTemplate bean（已配置 chaos.authorization.jwt.store-type=redis 或 chaos.authorization.jwk.store-type=redis）",
                    "引入 spring-boot-starter-data-redis（或 com.chaos:chaos-redis-starter）并配置 spring.data.redis.*，或将 store-type 改为 local"));
        }
        boolean viaJwtPrefix = properties.getJwt().getStoreType() == ChaosAuthorizationProperties.JwkStoreType.REDIS;
        String redisKey = viaJwtPrefix ? properties.getJwt().getRedisKey() : properties.getJwk().getRedisKey();
        Duration cacheTtl = viaJwtPrefix ? properties.getJwt().getCacheTtl() : properties.getJwk().getCacheTtl();
        return new RedisJwkSource(redisTemplate, redisKey, initialJwkSetSupplier, previousPublicKeys, cacheTtl);
    }

    static RegisteredClientRepository registeredClientRepository(
            BeanFactory beanFactory,
            ChaosAuthorizationProperties properties,
            List<RegisteredClient> clients) {
        RedisRegisteredClientRepository repository =
                new RedisRegisteredClientRepository(requireObjectRedisTemplate(beanFactory, "Redis client store mode"), properties);
        clients.forEach(repository::save);
        return repository;
    }

    static OAuth2AuthorizationService authorizationService(BeanFactory beanFactory, ChaosAuthorizationProperties properties) {
        return new RedisOAuth2AuthorizationService(requireObjectRedisTemplate(beanFactory, "Redis token mode"), properties);
    }

    static OAuth2AuthorizationConsentService authorizationConsentService(
            BeanFactory beanFactory,
            ChaosAuthorizationProperties properties) {
        return new RedisOAuth2AuthorizationConsentService(
                requireObjectRedisTemplate(beanFactory, "Redis authorization consent mode"), properties);
    }

    static JwtRevocationService jwtRevocationService(BeanFactory beanFactory) {
        return new RedisJwtRevocationService(beanFactory.getBean(StringRedisTemplate.class));
    }

    static AuthorizationSessionRegistry sessionRegistry(BeanFactory beanFactory, ChaosAuthorizationProperties properties) {
        return new RedisAuthorizationSessionRegistry(
                requireObjectRedisTemplate(beanFactory, "Redis authorization session registry"), properties);
    }

    /**
     * Redis token 模式下的互踢服务；授权存储不是 Redis 实现时返回 {@code null}，由调用方回退到通用实现。
     */
    static AuthorizationKickoutService kickoutService(
            OAuth2AuthorizationService authorizationService,
            ChaosAuthorizationProperties properties,
            JwtRevocationService jwtRevocationService,
            AuditEventPublisher auditEventPublisher) {
        if (authorizationService instanceof RedisOAuth2AuthorizationService redisAuthorizationService) {
            return new RedisAuthorizationKickoutService(
                    redisAuthorizationService,
                    properties,
                    jwtRevocationService,
                    auditEventPublisher
            );
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static RedisTemplate<Object, Object> objectRedisTemplate(BeanFactory beanFactory) {
        ResolvableType type = ResolvableType.forClassWithGenerics(RedisTemplate.class, Object.class, Object.class);
        return (RedisTemplate<Object, Object>) beanFactory.getBeanProvider(type).getIfAvailable();
    }

    private static RedisTemplate<Object, Object> requireObjectRedisTemplate(BeanFactory beanFactory, String mode) {
        RedisTemplate<Object, Object> redisTemplate = objectRedisTemplate(beanFactory);
        if (redisTemplate == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "授权服务器 " + mode + " 缺少 RedisTemplate",
                    mode + " requires a RedisTemplate bean",
                    "引入 spring-boot-starter-data-redis（或 com.chaos:chaos-redis-starter）并配置 spring.data.redis.*，或切换为 memory/jdbc 存储模式"));
        }
        if (redisTemplate.getConnectionFactory() != null) {
            return com.chaos.autoconfigure.redis.RedisSerializationSupport.createAuthorizationRedisTemplate(
                    redisTemplate.getConnectionFactory());
        }
        return redisTemplate;
    }
}
