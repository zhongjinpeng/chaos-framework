package com.chaos.web.reactive.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * {@link JwkSetFetchThrottle} 单元测试。
 */
class JwkSetFetchThrottleTest {

    private static final ClientRequest REQUEST =
            ClientRequest.create(HttpMethod.GET, URI.create("http://auth/oauth2/jwks")).build();

    private final AtomicLong nanos = new AtomicLong();

    private final JwkSetFetchThrottle throttle =
            new JwkSetFetchThrottle(Duration.ofSeconds(30), Duration.ofMillis(200), nanos::get);

    @Test
    void shouldServeLastJwkSetWithinMinimumInterval() {
        AtomicInteger calls = new AtomicInteger();
        ExchangeFunction remote = request -> {
            calls.incrementAndGet();
            return Mono.just(ClientResponse.create(HttpStatus.OK).body("{\"keys\":[" + calls.get() + "]}").build());
        };

        assertThat(body(remote)).isEqualTo("{\"keys\":[1]}");
        nanos.addAndGet(Duration.ofSeconds(10).toNanos());
        assertThat(body(remote)).isEqualTo("{\"keys\":[1]}");
        assertThat(calls).hasValue(1);

        nanos.addAndGet(Duration.ofSeconds(25).toNanos());
        assertThat(body(remote)).isEqualTo("{\"keys\":[2]}");
        assertThat(calls).hasValue(2);
    }

    @Test
    void shouldFailFastAfterRecentFailureAndTimeOutHangingFetch() {
        AtomicInteger calls = new AtomicInteger();
        ExchangeFunction hanging = request -> {
            calls.incrementAndGet();
            return Mono.never();
        };

        StepVerifier.create(throttle.filter(REQUEST, hanging)).expectError().verify(Duration.ofSeconds(5));
        StepVerifier.create(throttle.filter(REQUEST, hanging)).expectError(IllegalStateException.class)
                .verify(Duration.ofSeconds(5));
        assertThat(calls).hasValue(1);
    }

    @Test
    void shouldNotCacheErrorResponses() {
        ExchangeFunction failing = request -> Mono.just(ClientResponse.create(HttpStatus.BAD_GATEWAY).build());

        StepVerifier.create(throttle.filter(REQUEST, failing)).expectError().verify(Duration.ofSeconds(5));
        nanos.addAndGet(Duration.ofSeconds(31).toNanos());
        ExchangeFunction healthy = request -> Mono.just(ClientResponse.create(HttpStatus.OK).body("{}").build());
        assertThat(body(healthy)).isEqualTo("{}");
    }

    private String body(ExchangeFunction remote) {
        return throttle.filter(REQUEST, remote).flatMap(response -> response.bodyToMono(String.class)).block();
    }
}
