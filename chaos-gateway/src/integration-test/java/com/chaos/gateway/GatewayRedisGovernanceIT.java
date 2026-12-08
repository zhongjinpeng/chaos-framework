package com.chaos.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.filter.GatewayRateLimitFilter;
import com.chaos.gateway.filter.JwtAuthenticationGatewayFilter;
import com.chaos.gateway.ratelimit.GatewayRateLimitKeyResolver;
import com.chaos.gateway.ratelimit.RateLimiterGatewayAdapter;
import com.chaos.redis.key.RedisKeyPrefix;
import com.chaos.redis.ratelimit.RedissonRateLimiter;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.redis.token.RedisJwtRevocationService;
import com.chaos.test.containers.ChaosContainers;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Mono;

/**
 * 网关 Redis 限流与共享 JWT 撤销黑名单过滤链路真实容器集成测试。
 *
 * @author Michael
 * @since 1.0.0
 */
@Testcontainers
class GatewayRedisGovernanceIT {

    @Container
    private static final GenericContainer<?> REDIS = ChaosContainers.redis();

    private static LettuceConnectionFactory connectionFactory;

    private static StringRedisTemplate stringRedisTemplate;

    private static RedissonClient redissonClient;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        stringRedisTemplate = new StringRedisTemplate(connectionFactory);
        stringRedisTemplate.afterPropertiesSet();

        Config config = new Config();
        config.useSingleServer().setAddress("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        redissonClient = Redisson.create(config);
    }

    @AfterAll
    static void tearDown() {
        if (redissonClient != null) {
            redissonClient.shutdown();
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void shouldEnforceRedisRateLimitAcrossGatewayFilterChain() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setDefaultPermitsPerSecond(2);
        properties.getRateLimit().setKeyTypes(List.of(ChaosGatewayProperties.KeyType.IP, ChaosGatewayProperties.KeyType.PATH));

        GatewayRateLimitFilter rateLimitFilter = new GatewayRateLimitFilter(
                properties,
                new RateLimiterGatewayAdapter(new RedissonRateLimiter(redissonClient, RedisKeyPrefix.of("chaos:it:gw:rl:"))),
                new GatewayRateLimitKeyResolver());

        int passed = 0;
        int rejected429 = 0;
        long startNanos = System.nanoTime();
        for (int i = 0; i < 40; i++) {
            MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.get("/api/orders/list")
                            .remoteAddress(new InetSocketAddress("198.51.100.25", 50000 + i))
                            .build());
            rateLimitFilter.filter(exchange, ex -> {
                ex.getResponse().setStatusCode(HttpStatus.OK);
                return Mono.empty();
            }).block(Duration.ofSeconds(5));

            if (exchange.getResponse().getStatusCode() == HttpStatus.OK) {
                passed++;
            } else if (exchange.getResponse().getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                rejected429++;
            }
        }

        // 慢机器上请求会跨越多个 1 秒窗口，上限按实际经过的窗口数计算
        int windows = (int) Duration.ofNanos(System.nanoTime() - startNanos).toSeconds() + 2;
        assertThat(passed).isBetween(2, 2 * windows);
        assertThat(rejected429).isGreaterThan(0);
    }

    @Test
    void shouldPropagateValidJwtAndRejectRevokedTokenAcrossFilterChain() throws Exception {
        byte[] secretBytes = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        SecretKey secretKey = new SecretKeySpec(secretBytes, "HmacSHA256");
        ReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withSecretKey(secretKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        RedisJwtRevocationService revocationService = new RedisJwtRevocationService(stringRedisTemplate);
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.setAuthEnabled(true);
        properties.getJwt().setValidationEnabled(true);
        properties.getJwt().setRevocationCheckEnabled(true);
        properties.getRateLimit().setEnabled(true);
        properties.getRateLimit().setDefaultPermitsPerSecond(50);

        JwtAuthenticationGatewayFilter jwtFilter =
                new JwtAuthenticationGatewayFilter(properties, decoder, revocationService);
        GatewayRateLimitFilter rateLimitFilter = new GatewayRateLimitFilter(
                properties,
                new RateLimiterGatewayAdapter(new RedissonRateLimiter(redissonClient, RedisKeyPrefix.of("chaos:it:gw:chain:"))),
                new GatewayRateLimitKeyResolver());

        String jti = "gw-it-jti-1";
        String token = signJwt(secretBytes, jti, "user-1001", "tenant-alpha");

        AtomicReference<String> downstreamUser = new AtomicReference<>();
        AtomicReference<String> downstreamTenant = new AtomicReference<>();
        GatewayFilterChain fullChain = exchange -> jwtFilter.filter(exchange,
                authedExchange -> rateLimitFilter.filter(authedExchange, finalExchange -> {
                    downstreamUser.set(finalExchange.getRequest().getHeaders().getFirst(ChaosHeaders.USER_ID));
                    downstreamTenant.set(finalExchange.getRequest().getHeaders().getFirst(ChaosHeaders.TENANT_ID));
                    finalExchange.getResponse().setStatusCode(HttpStatus.OK);
                    return Mono.empty();
                }));

        MockServerWebExchange firstExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders/1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .remoteAddress(new InetSocketAddress("198.51.100.30", 51000))
                        .build());
        fullChain.filter(firstExchange).block(Duration.ofSeconds(5));

        assertThat(firstExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(downstreamUser.get()).isEqualTo("user-1001");
        assertThat(downstreamTenant.get()).isEqualTo("tenant-alpha");

        // 模拟授权中心注销或踢人写入共享 Redis 黑名单后，网关过滤链路应立即拒绝该令牌
        revocationService.revoke(jti, Duration.ofMinutes(5));
        downstreamUser.set(null);

        MockServerWebExchange revokedExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders/1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .remoteAddress(new InetSocketAddress("198.51.100.30", 51001))
                        .build());
        fullChain.filter(revokedExchange).block(Duration.ofSeconds(5));

        assertThat(revokedExchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(downstreamUser.get()).isNull();
    }

    private static String signJwt(byte[] secret, String jti, String userId, String tenantId) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .jwtID(jti)
                .subject(userId)
                .claim(ChaosJwtClaims.USER_ID, userId)
                .claim(ChaosJwtClaims.USERNAME, "alice")
                .claim(ChaosJwtClaims.TENANT_ID, tenantId)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(600)))
                .build();
        SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        signed.sign(new MACSigner(secret));
        return signed.serialize();
    }
}
