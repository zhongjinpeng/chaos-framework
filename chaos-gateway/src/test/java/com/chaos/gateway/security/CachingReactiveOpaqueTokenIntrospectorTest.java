package com.chaos.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.metrics.ChaosMeterNames;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.ReactiveOpaqueTokenIntrospector;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

/**
 * 带缓存与超时的 introspector 测试。
 */
class CachingReactiveOpaqueTokenIntrospectorTest {

    /**
     * 成功结果在 TTL 内应命中缓存，不重复调用授权服务器。
     */
    @Test
    void shouldCacheSuccessfulIntrospection() {
        AtomicInteger calls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return Mono.just(new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "1001"), null));
        };
        CachingReactiveOpaqueTokenIntrospector introspector =
                new CachingReactiveOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, Duration.ofSeconds(1));

        introspector.introspect("token").block();
        introspector.introspect("token").block();

        assertThat(calls).hasValue(1);
    }

    /**
     * 无效 token 进入负缓存，不进入成功缓存。
     */
    @Test
    void shouldNegativeCacheInvalidTokens() {
        AtomicInteger calls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return Mono.error(new BadOpaqueTokenException("inactive"));
        };
        CachingReactiveOpaqueTokenIntrospector introspector =
                new CachingReactiveOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, Duration.ofSeconds(1));

        StepVerifier.create(introspector.introspect("token")).expectError(BadOpaqueTokenException.class).verify();
        StepVerifier.create(introspector.introspect("token")).expectError(BadOpaqueTokenException.class).verify();

        assertThat(calls).hasValue(1);
        assertThat(introspector.cacheSize()).isZero();
    }

    /**
     * 基础设施故障不缓存。
     */
    @Test
    void shouldNotCacheInfrastructureFailures() {
        AtomicInteger calls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return Mono.error(new OAuth2IntrospectionException("unavailable"));
        };
        CachingReactiveOpaqueTokenIntrospector introspector =
                new CachingReactiveOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, Duration.ofSeconds(1));

        StepVerifier.create(introspector.introspect("token")).expectError(OAuth2IntrospectionException.class).verify();
        StepVerifier.create(introspector.introspect("token")).expectError(OAuth2IntrospectionException.class).verify();

        assertThat(calls).hasValue(2);
    }

    /**
     * 同一 token 的并发未命中共享一次远程调用。
     */
    @Test
    void shouldCoalesceConcurrentIntrospections() {
        AtomicInteger calls = new AtomicInteger();
        Sinks.One<OAuth2AuthenticatedPrincipal> remote = Sinks.one();
        ReactiveOpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return remote.asMono();
        };
        CachingReactiveOpaqueTokenIntrospector introspector =
                new CachingReactiveOpaqueTokenIntrospector(delegate, Duration.ZERO, 10, Duration.ofSeconds(5));

        Mono<OAuth2AuthenticatedPrincipal> first = introspector.introspect("token");
        Mono<OAuth2AuthenticatedPrincipal> second = introspector.introspect("token");
        StepVerifier.create(Mono.zip(first, second))
                .then(() -> remote.tryEmitValue(new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "1001"), null)))
                .assertNext(pair -> assertThat(pair.getT1()).isSameAs(pair.getT2()))
                .verifyComplete();
        assertThat(calls).hasValue(1);
    }

    /**
     * token 已接近过期时缓存 TTL 不能超过 token exp。
     */
    @Test
    void shouldNotCacheBeyondTokenExpiry() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        ReactiveOpaqueTokenIntrospector delegate = token -> Mono.just(new DefaultOAuth2AuthenticatedPrincipal(
                Map.of("sub", "1001", "exp", now), null));
        CachingReactiveOpaqueTokenIntrospector introspector = new CachingReactiveOpaqueTokenIntrospector(
                delegate, Duration.ofSeconds(30), 10, Duration.ofSeconds(1), Clock.fixed(now, ZoneOffset.UTC));

        introspector.introspect("token").block();

        assertThat(introspector.cacheSize()).isZero();
    }

    /**
     * 授权服务器无响应时必须在超时后失败。
     */
    @Test
    void shouldTimeoutSlowIntrospection() {
        CachingReactiveOpaqueTokenIntrospector introspector = new CachingReactiveOpaqueTokenIntrospector(
                token -> Mono.never(), Duration.ZERO, 10, Duration.ofMillis(50));

        StepVerifier.create(introspector.introspect("token")).expectError(TimeoutException.class).verify();
    }

    @Test
    void shouldReportIntrospectionCacheMetricsAndSupportEvictAndClear() {
        List<String> recorded = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        ReactiveOpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return Mono.just(new DefaultOAuth2AuthenticatedPrincipal(Map.of("sub", "1001"), null));
        };
        CachingReactiveOpaqueTokenIntrospector introspector = new CachingReactiveOpaqueTokenIntrospector(
                delegate,
                Duration.ofSeconds(30),
                10,
                Duration.ofSeconds(1),
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)));

        introspector.introspect("tok-1").block();
        introspector.introspect("tok-1").block();
        introspector.evict("tok-1");
        introspector.introspect("tok-1").block();
        introspector.clear();
        assertThat(introspector.cacheSize()).isZero();
        assertThat(calls).hasValue(2);
        assertThat(recorded).containsExactly(
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,miss",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,hit",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,miss");
    }

    /**
     * 负缓存命中只记 negative-hit，不记 miss；miss 只在真正发起远程调用时记录。
     */
    @Test
    void shouldNotCountNegativeHitAsMiss() {
        List<String> recorded = new ArrayList<>();
        CachingReactiveOpaqueTokenIntrospector introspector = new CachingReactiveOpaqueTokenIntrospector(
                token -> Mono.error(new BadOpaqueTokenException("inactive")),
                Duration.ofSeconds(30),
                10,
                Duration.ofSeconds(1),
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)));

        StepVerifier.create(introspector.introspect("bad")).expectError(BadOpaqueTokenException.class).verify();
        StepVerifier.create(introspector.introspect("bad")).expectError(BadOpaqueTokenException.class).verify();

        assertThat(recorded).containsExactly(
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,miss",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,negative-hit");
    }
}
