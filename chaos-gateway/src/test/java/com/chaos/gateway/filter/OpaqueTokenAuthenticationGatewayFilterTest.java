package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.config.GatewaySharedSettings;
import com.chaos.gateway.security.CachingReactiveOpaqueTokenIntrospector;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.trace.RequestTiming;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class OpaqueTokenAuthenticationGatewayFilterTest {

    /**
     * introspection 阶段耗时要和下游转发耗时分开统计，否则看不出是授权服务器慢还是业务服务慢。
     */
    @Test
    void shouldRecordOnlyIntrospectionBeforeForwardingCompletes() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);
        ReactiveOpaqueTokenIntrospector introspector = token -> Mono.just(
                new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "1001"), null));
        OpaqueTokenAuthenticationGatewayFilter filter =
                new OpaqueTokenAuthenticationGatewayFilter(properties, introspector);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token"));
        RequestTiming timing = RequestTiming.start();
        exchange.getAttributes().put(RequestTiming.ATTRIBUTE_NAME, timing);

        StepVerifier.create(filter.filter(exchange, ignored -> Mono.never()))
                .then(() -> assertThat(timing.snapshot().stageCounts()).containsEntry("auth", 1L))
                .thenCancel()
                .verify();
    }

    /**
     * token 无效时返回 401。
     */
    @Test
    void shouldReturnUnauthorizedForInactiveToken() {
        MockServerWebExchange exchange = runWith(token -> Mono.error(new BadOpaqueTokenException("inactive")));

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /**
     * 授权服务器故障时返回 503，而不是把基础设施故障伪装成登录失效。
     */
    @Test
    void shouldReturnServiceUnavailableWhenIntrospectionFails() {
        MockServerWebExchange exchange = runWith(token -> Mono.error(new OAuth2IntrospectionException("down")));

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    /**
     * introspection 结果不含身份 claim 时，客户端伪造的身份请求头不能透传。
     */
    @Test
    void shouldNotForwardSpoofedIdentityHeaders() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);
        OpaqueTokenAuthenticationGatewayFilter filter = new OpaqueTokenAuthenticationGatewayFilter(
                properties, token -> Mono.just(new DefaultOAuth2AuthenticatedPrincipal(
                        Map.of("sub", "1001", "clientId", "shop-web"), null)));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token")
                .header("X-User-Id", "1"));

        StepVerifier.create(filter.filter(exchange, next -> {
            assertThat(next.getRequest().getHeaders().containsHeader("X-User-Id")).isFalse();
            assertThat(GatewayExchangeAttributes.authenticatedClientId(next)).isEqualTo("shop-web");
            return Mono.empty();
        })).verifyComplete();
    }

    @Test
    void shouldReportSecurityAuthFailedMetricsOnOpaqueFailures() {
        List<String> recorded = new ArrayList<>();
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);

        // missing-token & invalid-token
        OpaqueTokenAuthenticationGatewayFilter filter = new OpaqueTokenAuthenticationGatewayFilter(
                properties,
                token -> Mono.error(new BadOpaqueTokenException("expired")),
                new com.chaos.audit.NoopAuditEventPublisher(),
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)),
                true);
        MockServerWebExchange missing = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders"));
        StepVerifier.create(filter.filter(missing, next -> Mono.empty())).verifyComplete();

        MockServerWebExchange invalid = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer bad-token"));
        StepVerifier.create(filter.filter(invalid, next -> Mono.empty())).verifyComplete();

        // no-introspector
        OpaqueTokenAuthenticationGatewayFilter noIntrospector = new OpaqueTokenAuthenticationGatewayFilter(
                properties,
                null,
                new com.chaos.audit.NoopAuditEventPublisher(),
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)),
                true);
        MockServerWebExchange missingIntrospector = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer some-token"));
        StepVerifier.create(noIntrospector.filter(missingIntrospector, next -> Mono.empty())).verifyComplete();

        assertThat(recorded).containsExactly(
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,gateway,reason,missing-token",
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,gateway,reason,invalid-token",
                ChaosMeterNames.SECURITY_AUTH_FAILED + ":source,gateway,reason,no-introspector");
    }

    /**
     * 退出登录或被踢下线的 opaque token 在本地 introspection 缓存命中期间也要立即拒绝，并剔除缓存。
     */
    @Test
    void shouldRejectRevokedOpaqueTokenAndEvictCache() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);
        AtomicInteger remoteCalls = new AtomicInteger();
        CachingReactiveOpaqueTokenIntrospector introspector = new CachingReactiveOpaqueTokenIntrospector(
                token -> {
                    remoteCalls.incrementAndGet();
                    return Mono.just(new DefaultOAuth2AuthenticatedPrincipal(
                            Map.of("sub", "1001", "jti", "jti-1", "exp", Instant.now().plusSeconds(300)), null));
                },
                Duration.ofSeconds(30),
                100,
                Duration.ofSeconds(1));
        Set<String> blacklist = ConcurrentHashMap.newKeySet();
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                return blacklist.contains(tokenId);
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
                blacklist.add(tokenId);
            }
        };
        OpaqueTokenAuthenticationGatewayFilter filter = new OpaqueTokenAuthenticationGatewayFilter(
                properties, introspector, new com.chaos.audit.NoopAuditEventPublisher(), null, true, revocationService);

        MockServerWebExchange first = exchange();
        StepVerifier.create(filter.filter(first, next -> Mono.empty())).verifyComplete();
        assertThat(first.getResponse().getStatusCode()).isNull();

        revocationService.revoke("jti-1", Duration.ofMinutes(5));
        MockServerWebExchange revoked = exchange();
        StepVerifier.create(filter.filter(revoked, next -> Mono.error(new AssertionError("不应转发")))).verifyComplete();
        assertThat(revoked.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(remoteCalls).hasValue(1);

        StepVerifier.create(filter.filter(exchange(), next -> Mono.empty())).verifyComplete();
        assertThat(remoteCalls).as("撤销后缓存已剔除，下一次重新 introspect").hasValue(2);
    }

    /**
     * 黑名单不可用且未开启 fail-open 时返回 503。
     */
    @Test
    void shouldFailClosedWhenRevocationServiceUnavailable() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);
        JwtRevocationService broken = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        OpaqueTokenAuthenticationGatewayFilter filter = new OpaqueTokenAuthenticationGatewayFilter(
                properties,
                token -> Mono.just(new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "1001"), null)),
                new com.chaos.audit.NoopAuditEventPublisher(), null, true, broken);
        MockServerWebExchange exchange = exchange();

        StepVerifier.create(filter.filter(exchange, next -> Mono.error(new AssertionError("不应转发")))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token"));
    }

    private MockServerWebExchange runWith(ReactiveOpaqueTokenIntrospector introspector) {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.shared().setTokenType(GatewaySharedSettings.TokenType.OPAQUE);
        OpaqueTokenAuthenticationGatewayFilter filter =
                new OpaqueTokenAuthenticationGatewayFilter(properties, introspector);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer access-token"));
        StepVerifier.create(filter.filter(exchange, next -> Mono.empty())).verifyComplete();
        return exchange;
    }
}
