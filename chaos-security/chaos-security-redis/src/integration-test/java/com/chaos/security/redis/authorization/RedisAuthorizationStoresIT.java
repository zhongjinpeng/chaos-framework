package com.chaos.security.redis.authorization;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.authorization.mfa.MfaChallenge;
import com.chaos.authorization.core.ChaosAuthorizationProperties;
import com.chaos.authorization.grant.ChaosAuthorizationGrantTypes;
import com.chaos.authorization.grant.LoginUserAuthenticationToken;
import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.authorization.session.AuthorizationSessionAttributes;
import com.chaos.authorization.token.RefreshTokenTombstone;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.test.containers.ChaosContainers;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Principal;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 真实 Redis 7 授权服务器核心存储（授权会话索引、多副本 JWK 协商轮换、RefreshToken 墓碑、短信验证码防刷）集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class RedisAuthorizationStoresIT {

    @Container
    private static final GenericContainer<?> REDIS = ChaosContainers.redis();

    private static LettuceConnectionFactory connectionFactory;

    private static StringRedisTemplate stringRedisTemplate;

    private static RedisTemplate<Object, Object> objectRedisTemplate;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();

        stringRedisTemplate = new StringRedisTemplate(connectionFactory);
        stringRedisTemplate.afterPropertiesSet();

        objectRedisTemplate = new RedisTemplate<>();
        objectRedisTemplate.setConnectionFactory(connectionFactory);
        objectRedisTemplate.setKeySerializer(RedisSerializer.string());
        objectRedisTemplate.setHashKeySerializer(RedisSerializer.string());
        objectRedisTemplate.afterPropertiesSet();
    }

    @AfterAll
    static void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void shouldPersistIndexRotateAndRemoveOAuth2AuthorizationsOnRealRedis() {
        ChaosAuthorizationProperties properties = new ChaosAuthorizationProperties();
        properties.getToken().setRedisKeyPrefix("chaos:it:authz");
        RedisOAuth2AuthorizationService service =
                new RedisOAuth2AuthorizationService(objectRedisTemplate, properties);

        OAuth2Authorization initial = buildAuthorization("auth-it-1", "acc-v1", "ref-v1", "tenant-1", "ios-1");
        service.save(initial);

        assertThat(service.findById("auth-it-1")).isNotNull();
        assertThat(service.findByToken("acc-v1", OAuth2TokenType.ACCESS_TOKEN)).isNotNull();
        assertThat(service.findByToken("ref-v1", OAuth2TokenType.REFRESH_TOKEN)).isNotNull();
        assertThat(service.findIdsByTenant("tenant-1")).contains("auth-it-1");
        assertThat(service.findIdsByTenantAndPrincipal("tenant-1", "1001")).contains("auth-it-1");
        assertThat(service.findIdsByTenantPrincipalClientAndDevice("tenant-1", "1001", "web-client", "ios-1"))
                .containsExactly("auth-it-1");

        // 轮换 refresh token 后旧 token 索引应立即失效
        OAuth2Authorization rotated = buildAuthorization("auth-it-1", "acc-v2", "ref-v2", "tenant-1", "ios-1");
        service.save(rotated);
        assertThat(service.findByToken("ref-v1", OAuth2TokenType.REFRESH_TOKEN)).isNull();
        assertThat(service.findByToken("ref-v2", OAuth2TokenType.REFRESH_TOKEN)).isNotNull();

        service.remove(rotated);
        assertThat(service.findById("auth-it-1")).isNull();
        assertThat(service.findIdsByTenant("tenant-1")).doesNotContain("auth-it-1");
    }

    @Test
    void shouldConvergeMultiReplicaJwkSetAndSupportOnlineKeyRotationOnRealRedis() throws Exception {
        RSAKey candidateA = generateRsa("kid-replica-a");
        RSAKey candidateB = generateRsa("kid-replica-b");
        String jwkKey = "chaos:it:jwk:set";

        RedisJwkSource replicaA = new RedisJwkSource(
                stringRedisTemplate, jwkKey, () -> new JWKSet(candidateA), List.of(), Duration.ofMinutes(5));
        RedisJwkSource replicaB = new RedisJwkSource(
                stringRedisTemplate, jwkKey, () -> new JWKSet(candidateB), List.of(), Duration.ofMinutes(5));

        JWKSelector allSelector = new JWKSelector(new JWKMatcher.Builder().build());
        List<JWK> keysA = replicaA.get(allSelector, null);
        List<JWK> keysB = replicaB.get(allSelector, null);
        assertThat(keysA).singleElement().satisfies(jwk -> {
            assertThat(jwk.getKeyID()).isEqualTo("kid-replica-a");
            assertThat(jwk.isPrivate()).isTrue();
        });
        assertThat(keysB).singleElement().extracting(JWK::getKeyID).isEqualTo("kid-replica-a");

        RSAKey rotatedKey = generateRsa("kid-rotated-2");
        // 两阶段轮换：立即启用时，旧签名私钥在下一次加载时退化为仅验签公钥（默认延迟内两把私钥并存）
        replicaA.rotate(rotatedKey, Duration.ZERO);
        replicaB.invalidateCache();

        List<JWK> afterRotation = replicaB.get(allSelector, null);
        assertThat(afterRotation).hasSize(2);
        assertThat(afterRotation.get(0).getKeyID()).isEqualTo("kid-rotated-2");
        assertThat(afterRotation.get(0).isPrivate()).isTrue();
        assertThat(afterRotation.get(1).getKeyID()).isEqualTo("kid-replica-a");
        assertThat(afterRotation.get(1).isPrivate()).isFalse();
    }

    @Test
    void shouldAtomicallyConsumeRefreshTokenTombstoneAndSmsCodeOnRealRedis() {
        RedisRefreshTokenTombstoneStore tombstoneStore =
                new RedisRefreshTokenTombstoneStore(stringRedisTemplate, "chaos:it:tombstone");
        RefreshTokenTombstone tombstone = new RefreshTokenTombstone("auth-99", "tenant-1", "1001", "web-client");
        tombstoneStore.put("hash-token-99", tombstone, Duration.ofMinutes(5));

        assertThat(tombstoneStore.consume("hash-token-99")).isEqualTo(tombstone);
        // Lua GET+DEL 保证第二次消费返回 null
        assertThat(tombstoneStore.consume("hash-token-99")).isNull();

        RedisSmsCodeStore smsCodeStore = new RedisSmsCodeStore(stringRedisTemplate, "chaos:it:sms");
        assertThat(smsCodeStore.tryAcquireSendCooldown("tenant-1", "13800138000", Duration.ofSeconds(60))).isTrue();
        assertThat(smsCodeStore.tryAcquireSendCooldown("tenant-1", "13800138000", Duration.ofSeconds(60))).isFalse();

        smsCodeStore.save("tenant-1", "13800138000", "digest-123456", Duration.ofMinutes(5));
        assertThat(smsCodeStore.consume("tenant-1", "13800138000", "wrong-digest")).isFalse();
        assertThat(smsCodeStore.consume("tenant-1", "13800138000", "digest-123456")).isTrue();
        assertThat(smsCodeStore.consume("tenant-1", "13800138000", "digest-123456")).isFalse();
    }

    /**
     * 登录失败限制器的尝试名额在多线程并发下不能超过阈值，基础设施故障可退还名额。
     */
    @Test
    void shouldAtomicallyAcquireLoginAttemptsOnRealRedis() throws Exception {
        RedisLoginFailureLimiter limiter = new RedisLoginFailureLimiter(
                stringRedisTemplate, "chaos:it:login-fail", 3, Duration.ofMinutes(15));
        int threads = 20;
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger acquired = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(threads)) {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    if (limiter.tryAcquireAttempt("*:alice")) {
                        acquired.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (java.util.concurrent.Future<?> future : futures) {
                future.get(10, java.util.concurrent.TimeUnit.SECONDS);
            }
        }
        assertThat(acquired.get()).isEqualTo(3);
        assertThat(limiter.isLocked("*:alice")).isTrue();
        assertThat(stringRedisTemplate.getExpire("chaos:it:login-fail:*:alice")).isPositive();

        limiter.releaseAttempt("*:alice");
        assertThat(limiter.isLocked("*:alice")).isFalse();
        assertThat(limiter.tryAcquireAttempt("*:alice")).isTrue();
        assertThat(limiter.tryAcquireAttempt("*:alice")).isFalse();

        limiter.reset("*:alice");
        limiter.releaseAttempt("*:alice");
        assertThat(stringRedisTemplate.hasKey("chaos:it:login-fail:*:alice")).isFalse();
    }

    private static OAuth2Authorization buildAuthorization(
            String id, String accessVal, String refreshVal, String tenantId, String deviceId) {
        RegisteredClient client = RegisteredClient.withId("web-client")
                .clientId("web-client")
                .clientSecret("{noop}secret")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false).build())
                .build();
        Instant now = Instant.now();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, accessVal, now, now.plusSeconds(1800));
        OAuth2RefreshToken refreshToken = new OAuth2RefreshToken(refreshVal, now, now.plusSeconds(3600));
        LoginUser loginUser = new LoginUser("1001", "alice", tenantId, Set.of("ROLE_USER"), Set.of());
        return OAuth2Authorization.withRegisteredClient(client)
                .id(id)
                .principalName("1001")
                .authorizationGrantType(ChaosAuthorizationGrantTypes.PASSWORD)
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .attribute(Principal.class.getName(), new LoginUserAuthenticationToken(loginUser))
                .attribute(AuthorizationSessionAttributes.LOGIN_CONTEXT,
                        new AuthorizationLoginContext("password", deviceId, "10.0.0.1", "IT-Agent"))
                .build();
    }

    private static RSAKey generateRsa(String keyId) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID(keyId)
                .build();
    }

    /**
     * 两步验证：尝试次数原子计数、过期、只能删除一次，口令时间步只能占用一次。
     */
    @Test
    void mfaChallengeShouldLimitAttemptsAndBeConsumedOnce() {
        RedisMfaChallengeStore store = new RedisMfaChallengeStore(stringRedisTemplate, "it:mfa:");
        MfaChallenge challenge = new MfaChallenge("token", new LoginUser("1", "alice", "t1", Set.of("r"), Set.of("p")),
                "web", "password", Instant.parse("2026-12-21T00:00:00Z"));
        store.save(challenge, Duration.ofMinutes(5));
        assertThat(stringRedisTemplate.getExpire("it:mfa:challenge:token")).isPositive();
        assertThat(store.attempt("token", 2)).contains(challenge);
        assertThat(store.attempt("token", 2)).contains(challenge);
        assertThat(store.attempt("token", 2)).isEmpty();
        assertThat(store.remove("token")).isTrue();
        assertThat(store.remove("token")).isFalse();
        assertThat(store.attempt("token", 9)).isEmpty();
        assertThat(store.claimOnce("totp:t1:1:5", Duration.ofMinutes(2))).isTrue();
        assertThat(store.claimOnce("totp:t1:1:5", Duration.ofMinutes(2))).isFalse();
    }
}
