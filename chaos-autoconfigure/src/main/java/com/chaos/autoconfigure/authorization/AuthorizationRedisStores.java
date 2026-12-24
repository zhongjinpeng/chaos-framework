package com.chaos.autoconfigure.authorization;

import com.chaos.audit.AuditEventPublisher;
import com.chaos.authorization.captcha.CaptchaStore;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.email.EmailCodeStore;
import com.chaos.authorization.kickout.AuthorizationKickoutService;
import com.chaos.authorization.kickout.AuthorizationSessionRegistry;
import com.chaos.authorization.password.LoginFailureLimiter;
import com.chaos.authorization.sms.SmsCodeStore;
import com.chaos.authorization.token.RefreshTokenTombstoneStore;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.ratelimit.RateLimiter;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.authorization.mfa.MfaChallengeStore;
import com.chaos.security.redis.authorization.RedisMfaChallengeStore;
import com.chaos.security.redis.authorization.AesGcmJwkSetProtector;
import com.chaos.security.redis.authorization.JwkSetProtector;
import com.chaos.security.redis.authorization.RedisAuthorizationKickoutService;
import com.chaos.security.redis.authorization.RedisAuthorizationRateLimiter;
import com.chaos.security.redis.authorization.RedisAuthorizationSessionRegistry;
import com.chaos.security.redis.authorization.RedisCaptchaStore;
import com.chaos.security.redis.authorization.RedisEmailCodeStore;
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
import java.time.Clock;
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

    /**
     * Redis JWKSet 中保留的签名/验签密钥数量上限，与 {@link RedisJwkSource} 默认值一致。
     */
    private static final int DEFAULT_MAX_RETAINED_JWKS = 8;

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

    static RateLimiter rateLimiter(BeanFactory beanFactory, ChaosAuthorizationProperties.RateLimit rateLimit) {
        return new RedisAuthorizationRateLimiter(
                beanFactory.getBean(StringRedisTemplate.class),
                rateLimit.getRedisKeyPrefix());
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

    static EmailCodeStore emailCodeStore(BeanFactory beanFactory, ChaosAuthorizationProperties properties) {
        return new RedisEmailCodeStore(
                beanFactory.getBean(StringRedisTemplate.class),
                properties.getEmail().getRedisKeyPrefix()
        );
    }

    static MfaChallengeStore mfaChallengeStore(BeanFactory beanFactory, String keyPrefix) {
        return new RedisMfaChallengeStore(beanFactory.getBean(StringRedisTemplate.class), keyPrefix);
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
                    "Redis JWK store mode requires a StringRedisTemplate bean（已配置 chaos.authorization.jwk.store-type=redis）",
                    "引入 spring-boot-starter-data-redis（或 com.chaos:chaos-redis-starter）并配置 spring.data.redis.*，或将 store-type 改为 local"));
        }
        String redisKey = properties.getJwk().getRedisKey();
        Duration cacheTtl = properties.getJwk().getCacheTtl();
        RedisJwkSource source = new RedisJwkSource(redisTemplate, redisKey, initialJwkSetSupplier, previousPublicKeys,
                cacheTtl, Clock.systemUTC(), DEFAULT_MAX_RETAINED_JWKS, JwkProtection.protector(properties));
        // 默认不把已有的明文 JWKSet 改写成密文：滚动升级期间旧实例读不了密文，会导致签发失败。
        // 全部实例升级并配置好加密密钥后，再开启迁移。
        source.setMigratePlaintext(properties.getJwk().isRedisEncryptionMigrate());
        source.setRotationActivationDelay(properties.getJwk().effectiveRotationActivationDelay());
        return source;
    }

    /**
     * 单独放在嵌套类里：{@code return new AesGcmJwkSetProtector(...)} 赋给 {@link JwkSetProtector} 返回值时，
     * JVM 校验所在类就要加载这两个类型。放在外层会让 {@link #isPresent(ClassLoader)} 在没有 chaos-security-redis 时
     * 先因 {@code NoClassDefFoundError} 失败，可选依赖隔离就失效了。
     */
    static final class JwkProtection {

        private JwkProtection() {
        }

        /**
         * 配置了 {@code chaos.authorization.jwk.redis-encryption-key} 时使用 AES-256-GCM 加密 Redis 中的 JWKSet，
         * 否则保持明文（启动诊断给出告警，生产模式下由 {@code AuthorizationProductionSafetyChecker} 拦截启动）。
         */
        static JwkSetProtector protector(ChaosAuthorizationProperties properties) {
            String secret = properties.getJwk().getRedisEncryptionKey();
            if (secret == null || secret.isBlank()) {
                return JwkSetProtector.plaintext();
            }
            try {
                return new AesGcmJwkSetProtector(secret);
            } catch (IllegalArgumentException ex) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "chaos.authorization.jwk.redis-encryption-key 无效",
                        ex.getMessage(),
                        "使用 openssl rand -base64 32 生成密钥，并在所有授权服务器实例上配置相同的值"), ex);
            }
        }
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
            AuditEventPublisher auditEventPublisher,
            AuthorizationSessionRegistry sessionRegistry) {
        if (authorizationService instanceof RedisOAuth2AuthorizationService redisAuthorizationService) {
            return new RedisAuthorizationKickoutService(
                    redisAuthorizationService,
                    properties,
                    jwtRevocationService,
                    auditEventPublisher,
                    sessionRegistry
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
