package com.chaos.web.reactive.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.RecordingChaosMetrics;
import com.chaos.security.api.auth.ChaosJwtClaims;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.token.JwtRevocationService;
import com.chaos.trace.log.MdcKeys;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import com.chaos.web.reactive.filter.ReactiveTraceWebFilter;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2TokenIntrospectionClaimNames;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * 响应式 Bearer 认证过滤器与资源服务器支撑单元测试。
 */
class ReactiveBearerAuthenticationWebFilterTest {

    @Test
    void shouldAuthenticateJwtPopulateContextMdcAndEnforceRevocation() {
        ReactiveResourceServerSettings properties = new ReactiveResourceServerSettings();
        properties.setEnabled(true);
        RecordingChaosMetrics metrics = new RecordingChaosMetrics();
        Set<String> blacklist = ConcurrentHashMap.newKeySet();
        blacklist.add("jti-revoked");

        ReactiveJwtDecoder decoder = token -> {
            if ("bad-jwt".equals(token)) {
                return Mono.error(new BadJwtException("invalid signature"));
            }
            if ("jwks-down-jwt".equals(token)) {
                return Mono.error(new JwtException("Couldn't retrieve remote JWK set"));
            }
            String jti = "revoked-jwt".equals(token) ? "jti-revoked" : "jti-ok";
            Jwt jwt = Jwt.withTokenValue(token)
                    .header("alg", "RS256")
                    .jti(jti)
                    .subject("sub-101")
                    .claim(ChaosJwtClaims.USER_ID, "u-101")
                    .claim(ChaosJwtClaims.USERNAME, "alice")
                    .claim(ChaosJwtClaims.TENANT_ID, "tenant-x")
                    .claim(ChaosJwtClaims.ROLES, List.of("admin", "auditor"))
                    .claim(ChaosJwtClaims.PERMISSIONS, "order:read, order:write")
                    .issuedAt(Instant.now().minusSeconds(10))
                    .expiresAt(Instant.now().plusSeconds(300))
                    .build();
            return Mono.just(jwt);
        };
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

        ReactiveTraceWebFilter traceFilter = new ReactiveTraceWebFilter("reactive-order");
        ReactiveBearerAuthenticationWebFilter authFilter = new ReactiveBearerAuthenticationWebFilter(
                properties, decoder, revocationService, null, metrics);

        // 1. 合法 JWT：提取 LoginUser、更新 RequestContextSnapshot 与 MDC
        MockServerWebExchange okExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer good-jwt")
                        .build());
        AtomicReference<LoginUser> ctxUser = new AtomicReference<>();
        AtomicReference<RequestContextSnapshot> ctxSnapshot = new AtomicReference<>();
        AtomicReference<String> mdcUser = new AtomicReference<>();
        AtomicReference<String> mdcTenant = new AtomicReference<>();

        traceFilter.filter(okExchange, ex1 -> authFilter.filter(ex1, ex2 ->
                        ReactiveSecurityContext.currentUser()
                                .zipWith(ReactiveRequestContext.current())
                                .doOnNext(tuple -> {
                                    ctxUser.set(tuple.getT1());
                                    ctxSnapshot.set(tuple.getT2());
                                    mdcUser.set(MDC.get(MdcKeys.USER_ID));
                                    mdcTenant.set(MDC.get(MdcKeys.TENANT_ID));
                                })
                                .then()))
                .block();

        assertThat(ctxUser.get()).isNotNull();
        assertThat(ctxUser.get().userId()).isEqualTo("u-101");
        assertThat(ctxUser.get().username()).isEqualTo("alice");
        assertThat(ctxUser.get().tenantId()).isEqualTo("tenant-x");
        assertThat(ctxUser.get().roles()).containsExactlyInAnyOrder("admin", "auditor");
        assertThat(ctxUser.get().permissions()).containsExactlyInAnyOrder("order:read", "order:write");
        assertThat(ctxSnapshot.get().userId()).isEqualTo("u-101");
        assertThat(ctxSnapshot.get().tenantId()).isEqualTo("tenant-x");
        assertThat(okExchange.<RequestContextSnapshot>getAttribute(ReactiveRequestContext.COMPAT_EXCHANGE_ATTRIBUTE))
                .isEqualTo(ctxSnapshot.get());
        assertThat(ReactiveSecurityContext.fromExchange(okExchange)).contains(ctxUser.get());
        assertThat(mdcUser).hasValue("u-101");
        assertThat(mdcTenant).hasValue("tenant-x");
        assertThat(MDC.get(MdcKeys.USER_ID)).isNull();

        // 2. 缺失 Bearer 头：401 + missing-token 埋点；白名单路径与 OPTIONS 预检直接放行
        MockServerWebExchange missingEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders").build());
        authFilter.filter(missingEx, ex -> Mono.empty()).block();
        assertThat(missingEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(missingEx.getResponse().getBodyAsString().block()).contains("COMMON_UNAUTHORIZED");

        MockServerWebExchange healthEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health/readiness").build());
        authFilter.filter(healthEx, ex -> Mono.empty()).block();
        assertThat(healthEx.getResponse().getStatusCode()).isNull();

        MockServerWebExchange traversalEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health/..%2fadmin").build());
        authFilter.filter(traversalEx, ex -> Mono.empty()).block();
        assertThat(traversalEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        MockServerWebExchange optionsEx = MockServerWebExchange.from(
                MockServerHttpRequest.method(HttpMethod.OPTIONS, "/api/orders").build());
        authFilter.filter(optionsEx, ex -> Mono.empty()).block();
        assertThat(optionsEx.getResponse().getStatusCode()).isNull();

        // 3. 签名非法与已拉黑撤销的 JWT：均返回 401 并打对应指标
        MockServerWebExchange invalidEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer bad-jwt")
                        .build());
        authFilter.filter(invalidEx, ex -> Mono.empty()).block();
        assertThat(invalidEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // JWKS 拉取失败等基础设施故障：503，不能当作令牌无效让用户被踢下线
        MockServerWebExchange jwksDownEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer jwks-down-jwt")
                        .build());
        authFilter.filter(jwksDownEx, ex -> Mono.empty()).block();
        assertThat(jwksDownEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        MockServerWebExchange revokedEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer revoked-jwt")
                        .build());
        authFilter.filter(revokedEx, ex -> Mono.empty()).block();
        assertThat(revokedEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        assertThat(metrics.recorded()).contains(
                ChaosMeterNames.SECURITY_AUTH_FAILED + "{source,resource-server,reason,missing-token}",
                ChaosMeterNames.SECURITY_AUTH_FAILED + "{source,resource-server,reason,invalid-token}",
                ChaosMeterNames.SECURITY_TOKEN_REVOKED + "{source,resource-server}",
                ChaosMeterNames.SECURITY_AUTH_FAILED + "{source,resource-server,reason,revoked-token}");
    }

    @Test
    void shouldHandleRevocationStoreFailureAndOpaqueTokenIntrospectionWithCache() {
        ReactiveResourceServerSettings props = new ReactiveResourceServerSettings();
        props.setEnabled(true);
        ReactiveJwtDecoder decoder = token -> Mono.just(Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("u-1")
                .expiresAt(Instant.now().plusSeconds(60))
                .build());
        JwtRevocationService brokenRevocation = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };

        // 默认 fail-closed：撤销存储不可用返回 503
        ReactiveBearerAuthenticationWebFilter failClosedFilter = new ReactiveBearerAuthenticationWebFilter(
                props, decoder, brokenRevocation, null, null);
        MockServerWebExchange closedEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer t1")
                        .build());
        failClosedFilter.filter(closedEx, ex -> Mono.empty()).block();
        assertThat(closedEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        // 开启 revocationFailOpen：降级放行
        props.getJwt().setRevocationFailOpen(true);
        MockServerWebExchange openEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer t1")
                        .build());
        failClosedFilter.filter(openEx, ex -> Mono.empty()).block();
        assertThat(openEx.getResponse().getStatusCode()).isNull();

        // Opaque Token 模式：缓存命中、BadOpaqueTokenException 401 与内省服务宕机 503
        props.setTokenType(ReactiveResourceServerSettings.TokenType.OPAQUE);
        RecordingChaosMetrics opaqueMetrics = new RecordingChaosMetrics();
        AtomicInteger remoteCalls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector rawIntrospector = token -> {
            if ("expired-ref".equals(token)) {
                return Mono.error(new BadOpaqueTokenException("inactive"));
            }
            if ("timeout-ref".equals(token)) {
                return Mono.error(new IllegalStateException("auth server down"));
            }
            remoteCalls.incrementAndGet();
            return Mono.just(new DefaultOAuth2AuthenticatedPrincipal(
                    "bob",
                    Map.of(
                            OAuth2TokenIntrospectionClaimNames.SUB, "u-202",
                            ChaosJwtClaims.TENANT_ID, "tenant-o",
                            ChaosJwtClaims.ROLES, List.of("editor"),
                            ChaosJwtClaims.PERMISSIONS, List.of("doc:edit"),
                            OAuth2TokenIntrospectionClaimNames.EXP, Instant.now().plusSeconds(120)),
                    List.of(new SimpleGrantedAuthority("ROLE_editor"))));
        };
        ReactiveOpaqueTokenIntrospector cachedIntrospector = ReactiveResourceServerSupport.wrapWithCacheAndTimeout(
                rawIntrospector, Duration.ofSeconds(30), 100, Duration.ofSeconds(2), opaqueMetrics);
        ReactiveBearerAuthenticationWebFilter opaqueFilter = new ReactiveBearerAuthenticationWebFilter(
                props, null, null, cachedIntrospector, opaqueMetrics);

        for (int i = 0; i < 2; i++) {
            MockServerWebExchange refEx = MockServerWebExchange.from(
                    MockServerHttpRequest.get("/api/docs")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer ok-ref")
                            .build());
            opaqueFilter.filter(refEx, ex -> Mono.empty()).block();
            assertThat(ReactiveSecurityContext.fromExchange(refEx).orElseThrow().userId()).isEqualTo("u-202");
        }
        assertThat(remoteCalls).hasValue(1);

        MockServerWebExchange badRefEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/docs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer expired-ref")
                        .build());
        opaqueFilter.filter(badRefEx, ex -> Mono.empty()).block();
        assertThat(badRefEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        MockServerWebExchange downRefEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/docs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer timeout-ref")
                        .build());
        opaqueFilter.filter(downRefEx, ex -> Mono.empty()).block();
        assertThat(downRefEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        assertThat(opaqueMetrics.recorded()).contains(
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + "{outcome,miss}",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + "{outcome,hit}");
    }

    /**
     * 不带终端用户的 client_credentials 服务令牌：以客户端身份认证，保留可信代理透传的租户与用户（与 Servlet 一致）。
     */
    @Test
    void shouldKeepTrustedContextForClientCredentialsServiceToken() {
        ReactiveResourceServerSettings properties = new ReactiveResourceServerSettings();
        properties.setEnabled(true);
        ReactiveJwtDecoder decoder = token -> Mono.just(Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("order-service")
                .claim(ChaosJwtClaims.GRANT_TYPE, "client_credentials")
                .claim(ChaosJwtClaims.CLIENT_ID, "order-service")
                .issuedAt(Instant.now().minusSeconds(10))
                .expiresAt(Instant.now().plusSeconds(300))
                .build());
        ReactiveBearerAuthenticationWebFilter authFilter = new ReactiveBearerAuthenticationWebFilter(
                properties, decoder, null, null, new RecordingChaosMetrics());
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer service-jwt")
                        .build());
        ReactiveRequestContext.putInExchange(exchange,
                RequestContextSnapshot.empty().withTenantId("tenant-a").withUserId("u-7"));
        AtomicReference<LoginUser> principal = new AtomicReference<>();
        AtomicReference<RequestContextSnapshot> context = new AtomicReference<>();

        authFilter.filter(exchange, ex -> ReactiveSecurityContext.currentUser()
                        .zipWith(ReactiveRequestContext.current())
                        .doOnNext(tuple -> {
                            principal.set(tuple.getT1());
                            context.set(tuple.getT2());
                        })
                        .then())
                .block();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
        assertThat(principal.get().userId()).isEqualTo("order-service");
        assertThat(context.get().tenantId()).isEqualTo("tenant-a");
        assertThat(context.get().userId()).isEqualTo("u-7");
    }

    @Test
    void shouldValidateJwtDecoderAndOpaqueIntrospectorFactoryInputs() {
        ReactiveResourceServerSettings.Jwt jwt = new ReactiveResourceServerSettings.Jwt();
        assertThatThrownBy(() -> ReactiveResourceServerSupport.createJwtDecoder(jwt))
                .isInstanceOf(ChaosDiagnosticException.class);

        jwt.setJwkSetUri("http://localhost:9000/oauth2/jwks");
        jwt.setIssuerUri("http://localhost:9000");
        jwt.setAudiences(List.of("order-service"));
        assertThat(ReactiveResourceServerSupport.createJwtDecoder(jwt)).isNotNull();

        jwt.setJwsAlgorithms(List.of("none"));
        assertThatThrownBy(() -> ReactiveResourceServerSupport.createJwtDecoder(jwt))
                .isInstanceOf(IllegalStateException.class);

        ReactiveResourceServerSettings.OpaqueToken opaque = new ReactiveResourceServerSettings.OpaqueToken();
        opaque.setIntrospectionUri("http://localhost:9000/oauth2/introspect");
        assertThatThrownBy(() -> ReactiveResourceServerSupport.createOpaqueTokenIntrospector(opaque, null))
                .isInstanceOf(ChaosDiagnosticException.class);

        opaque.setClientId("svc");
        opaque.setClientSecret("secret");
        ReactiveOpaqueTokenIntrospector created =
                ReactiveResourceServerSupport.createOpaqueTokenIntrospector(opaque, null);
        assertThat(created).isNotNull();

        StepVerifier.create(ReactiveSecurityContext.currentUser()).verifyComplete();
    }

    /**
     * Opaque 模式下，授权服务器写入黑名单的 token（jti 优先、无 jti 时取摘要）必须 401，并剔除本地内省缓存。
     */
    @Test
    void shouldRejectRevokedOpaqueTokenAndEvictIntrospectionCache() {
        ReactiveResourceServerSettings props = new ReactiveResourceServerSettings();
        props.setEnabled(true);
        props.setTokenType(ReactiveResourceServerSettings.TokenType.OPAQUE);
        Set<String> revoked = ConcurrentHashMap.newKeySet();
        JwtRevocationService revocationService = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                return revoked.contains(tokenId);
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
                revoked.add(tokenId);
            }
        };
        AtomicInteger remoteCalls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector raw = token -> {
            remoteCalls.incrementAndGet();
            Map<String, Object> attributes = new java.util.HashMap<>();
            attributes.put(OAuth2TokenIntrospectionClaimNames.SUB, "u-9");
            attributes.put(OAuth2TokenIntrospectionClaimNames.EXP, Instant.now().plusSeconds(120));
            if ("with-jti".equals(token)) {
                attributes.put(OAuth2TokenIntrospectionClaimNames.JTI, "jti-9");
            }
            return Mono.just(new DefaultOAuth2AuthenticatedPrincipal("u-9", attributes, List.of()));
        };
        ReactiveOpaqueTokenIntrospector cached = ReactiveResourceServerSupport.wrapWithCacheAndTimeout(
                raw, Duration.ofSeconds(30), 100, Duration.ofSeconds(2), null);
        RecordingChaosMetrics metrics = new RecordingChaosMetrics();
        ReactiveBearerAuthenticationWebFilter filter = new ReactiveBearerAuthenticationWebFilter(
                props, null, revocationService, cached, metrics);

        assertThat(opaqueStatus(filter, "with-jti")).isNull();
        assertThat(opaqueStatus(filter, "no-jti")).isNull();
        assertThat(remoteCalls).hasValue(2);

        revoked.add("jti-9");
        revoked.add(com.chaos.security.api.token.JwtTokenIds.fromTokenValue("no-jti"));
        assertThat(opaqueStatus(filter, "with-jti")).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(opaqueStatus(filter, "no-jti")).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(metrics.recorded()).contains(ChaosMeterNames.SECURITY_TOKEN_REVOKED + "{source,resource-server}");

        // 命中黑名单后缓存已剔除：下次请求重新内省
        assertThat(opaqueStatus(filter, "with-jti")).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(remoteCalls).hasValue(3);

        // 黑名单存储故障：默认 fail-closed 返回 503
        JwtRevocationService broken = new JwtRevocationService() {
            @Override
            public boolean isRevoked(String tokenId) {
                throw new IllegalStateException("redis down");
            }

            @Override
            public void revoke(String tokenId, Duration ttl) {
            }
        };
        ReactiveBearerAuthenticationWebFilter brokenFilter = new ReactiveBearerAuthenticationWebFilter(
                props, null, broken, cached, null);
        assertThat(opaqueStatus(brokenFilter, "other")).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        // 关闭撤销检查时不查询黑名单
        props.getJwt().setRevocationCheckEnabled(false);
        assertThat(opaqueStatus(brokenFilter, "other")).isNull();
    }

    private static HttpStatus opaqueStatus(ReactiveBearerAuthenticationWebFilter filter, String token) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/docs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .build());
        filter.filter(exchange, ex -> Mono.empty()).block();
        return exchange.getResponse().getStatusCode() == null
                ? null
                : HttpStatus.valueOf(exchange.getResponse().getStatusCode().value());
    }
}
