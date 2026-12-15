package com.chaos.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.gateway.config.ChaosGatewayProperties;
import com.chaos.gateway.ratelimit.RateLimiterGatewayAdapter;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * 鉴权前按 IP 限流过滤器测试。
 */
class GatewayPreAuthRateLimitFilterTest {

    /**
     * 默认关闭（0），不影响现有行为。
     */
    @Test
    void shouldBeDisabledByDefault() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        assertThat(properties.getRateLimit().getPreAuthPermitsPerSecond()).isZero();
        GatewayPreAuthRateLimitFilter filter = filter(properties);
        AtomicInteger passed = new AtomicInteger();

        for (int i = 0; i < 5; i++) {
            StepVerifier.create(filter.filter(exchange("10.0.0.1"), next -> {
                passed.incrementAndGet();
                return Mono.empty();
            })).verifyComplete();
        }

        assertThat(passed).hasValue(5);
    }

    /**
     * 启用后同一 IP 超出许可数返回 429，不同 IP 互不影响。
     */
    @Test
    void shouldLimitPerClientIpBeforeAuthentication() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.getRateLimit().setPreAuthPermitsPerSecond(1);
        GatewayPreAuthRateLimitFilter filter = filter(properties);
        MockServerWebExchange first = exchange("10.0.0.1");
        MockServerWebExchange second = exchange("10.0.0.1");
        MockServerWebExchange other = exchange("10.0.0.2");

        StepVerifier.create(filter.filter(first, next -> Mono.empty())).verifyComplete();
        StepVerifier.create(filter.filter(second, next -> Mono.empty())).verifyComplete();
        StepVerifier.create(filter.filter(other, next -> Mono.empty())).verifyComplete();

        assertThat(first.getResponse().getStatusCode()).isNull();
        assertThat(second.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(other.getResponse().getStatusCode()).isNull();
    }

    @Test
    void shouldNotCountCorsPreflight() {
        ChaosGatewayProperties properties = new ChaosGatewayProperties();
        properties.getRateLimit().setPreAuthPermitsPerSecond(1);
        GatewayPreAuthRateLimitFilter filter = filter(properties);
        MockServerWebExchange preflight = MockServerWebExchange.from(MockServerHttpRequest.options("/api/orders")
                .remoteAddress(new java.net.InetSocketAddress("10.0.0.3", 12345)));
        MockServerWebExchange real = exchange("10.0.0.3");

        StepVerifier.create(filter.filter(preflight, next -> Mono.empty())).verifyComplete();
        StepVerifier.create(filter.filter(real, next -> Mono.empty())).verifyComplete();

        assertThat(preflight.getResponse().getStatusCode()).isNull();
        assertThat(real.getResponse().getStatusCode()).isNull();
    }

    private static GatewayPreAuthRateLimitFilter filter(ChaosGatewayProperties properties) {
        return new GatewayPreAuthRateLimitFilter(properties,
                new RateLimiterGatewayAdapter(new InMemoryRateLimiter(), Schedulers.immediate()), null);
    }

    private static MockServerWebExchange exchange(String remoteIp) {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/orders")
                .remoteAddress(new java.net.InetSocketAddress(remoteIp, 12345)));
    }
}
