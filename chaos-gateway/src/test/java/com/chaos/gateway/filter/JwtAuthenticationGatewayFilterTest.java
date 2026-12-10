package com.chaos.gateway.filter;

import static com.chaos.gateway.filter.GatewayFilterTestSupport.responseBody;
import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.test.audit.CapturingAuditEventPublisher;
import com.chaos.trace.RequestTiming;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Gateway JWT 鉴权过滤器测试。
 */
class JwtAuthenticationGatewayFilterTest {

    /**
     * 开启 JWT 校验但没有 decoder 时必须拒绝请求。
     */
    @Test
    void shouldDenyWhenValidationEnabledWithoutDecoder() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, null, null);
        MockServerWebExchange exchange = exchangeWithBearer();

        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(responseBody(exchange)).contains("\"code\":\"COMMON_UNAUTHORIZED\"");
    }

    /**
     * 鉴权拒绝时应发布网关审计事件。
     */
    @Test
    void shouldPublishAuditEventWhenDenied() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        CapturingAuditEventPublisher publisher = new CapturingAuditEventPublisher();
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, null, null, publisher);
        MockServerWebExchange exchange = exchangeWithBearer();

        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();

        assertThat(publisher.events()).hasSize(1);
        assertThat(publisher.events().getFirst().action()).isEqualTo("gateway.auth.denied");
        assertThat(publisher.events().getFirst().uri()).isEqualTo("/api/orders");
    }

    /**
     * JWT 已撤销时必须拒绝请求。
     */
    @Test
    void shouldDenyRevokedJwt() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                return true;
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, revocationService);
        MockServerWebExchange exchange = exchangeWithBearer();

        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(responseBody(exchange)).contains("\"message\":\"unauthorized\"");
    }

    /**
     * 令牌本身无效（签名、过期等 BadJwtException）返回 401。
     */
    @Test
    void shouldReturn401ForInvalidJwt() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        ReactiveJwtDecoder decoder = token -> Mono.error(new BadJwtException("signature invalid"));
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = exchangeWithBearer();

        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /**
     * JWKS 拉取失败等基础设施故障不是令牌无效，应返回 503 而不是 401。
     */
    @Test
    void shouldReturn503WhenJwksUnavailable() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        ReactiveJwtDecoder decoder = token -> Mono.error(new JwtException(
                "An error occurred while attempting to decode the Jwt: Couldn't retrieve remote JWK set"));
        AtomicBoolean forwarded = new AtomicBoolean();
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = exchangeWithBearer();

        StepVerifier.create(filter.filter(exchange, next -> {
            forwarded.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(forwarded).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(responseBody(exchange)).contains("\"code\":\"COMMON_SERVICE_UNAVAILABLE\"");
    }

    /**
     * 转发还没结束时只应记录认证阶段耗时，否则下游慢会被算进网关自身的鉴权耗时。
     */
    @Test
    void shouldRecordOnlyAuthenticationBeforeForwardingCompletes() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationCheckEnabled(false);
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = exchangeWithBearer();
        RequestTiming timing = RequestTiming.start();
        exchange.getAttributes().put(RequestTiming.ATTRIBUTE_NAME, timing);

        StepVerifier.create(filter.filter(exchange, ignored -> Mono.never()))
                .then(() -> assertThat(timing.snapshot().stageCounts()).containsEntry("auth", 1L))
                .thenCancel()
                .verify();
    }

    /**
     * token 不含 userId/tenantId claim 时，客户端伪造的身份请求头不能透传给下游。
     */
    @Test
    void shouldNotForwardSpoofedIdentityHeadersWhenClaimsMissing() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationCheckEnabled(false);
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token")
                .header("X-User-Id", "1")
                .header("X-Tenant-Id", "tenant-b"));

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().containsHeader("X-User-Id")).isFalse();
            assertThat(next.getRequest().getHeaders().containsHeader("X-Tenant-Id")).isFalse();
            return Mono.empty();
        })).verifyComplete();
    }

    /**
     * token 含身份 claim 时以 claim 覆盖客户端请求头，并写入 exchange attribute 供后续过滤器使用。
     */
    @Test
    void shouldOverrideIdentityHeadersWithClaims() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationCheckEnabled(false);
        ReactiveJwtDecoder decoder = token -> Mono.just(new Jwt(
                "access-token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                java.util.Map.of("alg", "RS256"),
                java.util.Map.of("sub", "1001", "userId", "1001", "tenantId", "tenant-a")
        ));
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token")
                .header("X-User-Id", "1"));

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().get("X-User-Id")).containsExactly("1001");
            assertThat(next.getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("tenant-a");
            assertThat(GatewayExchangeAttributes.authenticatedTenantId(next)).isEqualTo("tenant-a");
            return Mono.empty();
        })).verifyComplete();
    }

    /**
     * 黑名单存储超时且 revocationFailOpen=false（默认）时应受控返回 503 JSON 响应而非 500。
     */
    @Test
    void shouldReturn503JsonWhenRevocationServiceFailsAndFailClosed() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        JwtRevocationService brokenRevocation = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                throw new IllegalStateException("Redis timeout");
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        List<String> recordedMetrics = new ArrayList<>();
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(
                properties,
                decoder,
                brokenRevocation,
                new CapturingAuditEventPublisher(),
                (name, tags) -> recordedMetrics.add(name + ":" + String.join(",", tags)));
        MockServerWebExchange exchange = exchangeWithBearer();
        AtomicBoolean downstreamCalled = new AtomicBoolean();

        StepVerifier.create(filter.filter(exchange, next -> {
            downstreamCalled.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(downstreamCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(responseBody(exchange)).contains("\"code\":\"COMMON_SERVICE_UNAVAILABLE\"");
        assertThat(recordedMetrics).contains(
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,gateway,reason,revocation-unavailable");
    }

    /**
     * 黑名单存储超时且显式开启 revocationFailOpen=true 时应记录指标并放行。
     */
    @Test
    void shouldAllowAndRecordMetricWhenRevocationServiceFailsAndFailOpenEnabled() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationFailOpen(true);
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        JwtRevocationService brokenRevocation = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                throw new IllegalStateException("Redis timeout");
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        List<String> recordedMetrics = new ArrayList<>();
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(
                properties,
                decoder,
                brokenRevocation,
                new CapturingAuditEventPublisher(),
                (name, tags) -> recordedMetrics.add(name + ":" + String.join(",", tags)));
        MockServerWebExchange exchange = exchangeWithBearer();
        AtomicBoolean downstreamCalled = new AtomicBoolean();

        StepVerifier.create(filter.filter(exchange, next -> {
            downstreamCalled.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(downstreamCalled).isTrue();
        assertThat(recordedMetrics).contains(
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,gateway,reason,revocation-error-fail-open");
    }

    /**
     * revocationCheckEnabled=false 时不调用 JwtRevocationService。
     */
    @Test
    void shouldSkipRevocationCheckWhenDisabled() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationCheckEnabled(false);
        ReactiveJwtDecoder decoder = token -> Mono.just(jwt());
        AtomicBoolean revocationCalled = new AtomicBoolean();
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                revocationCalled.set(true);
                return true;
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        JwtAuthenticationGatewayFilter filter =
                new JwtAuthenticationGatewayFilter(properties, decoder, revocationService);
        MockServerWebExchange exchange = exchangeWithBearer();
        AtomicBoolean downstreamCalled = new AtomicBoolean();

        StepVerifier.create(filter.filter(exchange, next -> {
            downstreamCalled.set(true);
            return Mono.empty();
        })).verifyComplete();

        assertThat(revocationCalled).isFalse();
        assertThat(downstreamCalled).isTrue();
    }

    private MockServerWebExchange exchangeWithBearer() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token"));
    }

    private Jwt jwt() {
        return new Jwt(
                "access-token",
                Instant.now(),
                Instant.now().plusSeconds(60),
                java.util.Map.of("alg", "none"),
                java.util.Map.of("sub", "1001")
        );
    }


    /**
     * Bearer 方案名大小写不敏感（RFC 7235），小写 bearer 也应能通过认证。
     */
    @Test
    void shouldAcceptCaseInsensitiveBearerScheme() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().getJwt().setRevocationCheckEnabled(false);
        ReactiveJwtDecoder decoder = token -> "access-token".equals(token)
                ? Mono.just(jwt()) : Mono.error(new AssertionError(token));
        JwtAuthenticationGatewayFilter filter = new JwtAuthenticationGatewayFilter(properties, decoder, null);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "bearer  access-token "));

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(GatewayExchangeAttributes.isAuthenticated(next)).isTrue();
            return Mono.empty();
        })).verifyComplete();
    }
}
