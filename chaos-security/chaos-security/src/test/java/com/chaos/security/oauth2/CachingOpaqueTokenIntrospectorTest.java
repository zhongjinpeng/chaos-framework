package com.chaos.security.oauth2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.metrics.ChaosMeterNames;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;

/**
 * 资源服务器侧 introspection 缓存测试。
 */
class CachingOpaqueTokenIntrospectorTest {

    private static final Instant NOW = Instant.parse("2026-09-15T00:00:00Z");

    /**
     * TTL 内重复校验同一个 token 只调用一次授权服务器。
     */
    @Test
    void shouldCacheSuccessfulIntrospection() {
        AtomicInteger calls = new AtomicInteger();
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return principal(NOW.plusSeconds(3600));
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, fixedClock(NOW));

        introspector.introspect("token-a");
        introspector.introspect("token-a");

        assertThat(calls).hasValue(1);
        assertThat(introspector.cacheSize()).isEqualTo(1);
    }

    /**
     * 授权服务器判定无效的 token 进入短期负缓存，不重复调用授权服务器，也不进入成功缓存。
     */
    @Test
    void shouldNegativeCacheInvalidTokens() {
        AtomicInteger calls = new AtomicInteger();
        MutableClock clock = new MutableClock(NOW);
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            throw new BadOpaqueTokenException("inactive");
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, clock);

        assertThatThrownBy(() -> introspector.introspect("bad")).isInstanceOf(BadOpaqueTokenException.class);
        assertThatThrownBy(() -> introspector.introspect("bad")).isInstanceOf(BadOpaqueTokenException.class);
        assertThat(calls).hasValue(1);
        assertThat(introspector.cacheSize()).isZero();

        clock.now = NOW.plusSeconds(11);
        assertThatThrownBy(() -> introspector.introspect("bad")).isInstanceOf(BadOpaqueTokenException.class);
        assertThat(calls).hasValue(2);
    }

    /**
     * 授权服务器故障（非 token 无效）不缓存，下次请求必须重新校验。
     */
    @Test
    void shouldNotCacheInfrastructureFailures() {
        AtomicInteger calls = new AtomicInteger();
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            throw new OAuth2IntrospectionException("unavailable");
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, fixedClock(NOW));

        assertThatThrownBy(() -> introspector.introspect("t")).isInstanceOf(OAuth2IntrospectionException.class);
        assertThatThrownBy(() -> introspector.introspect("t")).isInstanceOf(OAuth2IntrospectionException.class);

        assertThat(calls).hasValue(2);
    }

    /**
     * 同一 token 的并发未命中合并为一次远程调用。
     */
    @Test
    void shouldCoalesceConcurrentIntrospections() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return principal(NOW.plusSeconds(3600));
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ZERO, 10, fixedClock(NOW));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<OAuth2AuthenticatedPrincipal> first = executor.submit(() -> introspector.introspect("shared"));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<OAuth2AuthenticatedPrincipal> second = executor.submit(() -> introspector.introspect("shared"));
            Thread.sleep(100);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isSameAs(second.get(5, TimeUnit.SECONDS));
            assertThat(calls).hasValue(1);
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * token 自身 exp 早于缓存 TTL 时，以 exp 为准，过期后重新调用授权服务器。
     */
    @Test
    void shouldNotCacheBeyondTokenExpiry() {
        AtomicInteger calls = new AtomicInteger();
        MutableClock clock = new MutableClock(NOW);
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return principal(NOW.plusSeconds(5));
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 10, clock);

        introspector.introspect("short-lived");
        clock.now = NOW.plusSeconds(6);
        introspector.introspect("short-lived");

        assertThat(calls).hasValue(2);
    }

    /**
     * cacheTtl 为 0 时关闭缓存，每次都直接委托。
     */
    @Test
    void shouldBypassCacheWhenTtlIsZero() {
        AtomicInteger calls = new AtomicInteger();
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return principal(NOW.plusSeconds(3600));
        };
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ZERO, 10, fixedClock(NOW));

        introspector.introspect("token");
        introspector.introspect("token");

        assertThat(calls).hasValue(2);
    }

    /**
     * 缓存写满且全部有效时放弃写入，但仍返回校验结果。
     */
    @Test
    void shouldStillAuthenticateWhenCacheIsFull() {
        OpaqueTokenIntrospector delegate = token -> principal(NOW.plusSeconds(3600));
        CachingOpaqueTokenIntrospector introspector =
                new CachingOpaqueTokenIntrospector(delegate, Duration.ofSeconds(30), 1, fixedClock(NOW));

        introspector.introspect("first");
        OAuth2AuthenticatedPrincipal second = introspector.introspect("second");

        assertThat(second).isNotNull();
        assertThat(introspector.cacheSize()).isEqualTo(1);
    }

    @Test
    void shouldReportIntrospectionCacheMetricsAndSupportEvictAndClear() {
        List<String> recorded = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        OpaqueTokenIntrospector delegate = token -> {
            calls.incrementAndGet();
            return principal(NOW.plusSeconds(3600));
        };
        CachingOpaqueTokenIntrospector introspector = new CachingOpaqueTokenIntrospector(
                delegate,
                Duration.ofSeconds(30),
                10,
                fixedClock(NOW),
                (name, tags) -> recorded.add(name + ":" + String.join(",", tags)));

        introspector.introspect("tok-1");
        introspector.introspect("tok-1");
        introspector.evict("tok-1");
        introspector.introspect("tok-1");
        introspector.clear();

        assertThat(introspector.cacheSize()).isZero();
        assertThat(calls).hasValue(2);
        assertThat(recorded).containsExactly(
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,miss",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,hit",
                ChaosMeterNames.SECURITY_INTROSPECTION_CACHE + ":outcome,miss");
    }

    private static OAuth2AuthenticatedPrincipal principal(Instant expiresAt) {
        return new DefaultOAuth2AuthenticatedPrincipal(
                "user", Map.of("sub", "user", "exp", expiresAt), List.of());
    }

    private static Clock fixedClock(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    /**
     * 可手动推进时间的测试时钟。
     */
    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
