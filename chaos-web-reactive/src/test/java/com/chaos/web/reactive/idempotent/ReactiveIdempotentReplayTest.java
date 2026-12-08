package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 响应式幂等响应回放测试。
 */
class ReactiveIdempotentReplayTest {

    private final ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();

    private final AtomicInteger executions = new AtomicInteger();

    private final ReactiveIdempotentWebFilter filter;

    ReactiveIdempotentReplayTest() {
        properties.getIdempotent().getReplay().setEnabled(true);
        filter = new ReactiveIdempotentWebFilter(properties, new InMemoryReactiveIdempotentRepository(100), null, null,
                new InMemoryIdempotentRecordStore(100));
    }

    @Test
    void shouldReplayFirstSuccessfulResponse() {
        MockServerHttpResponse first = call(HttpStatus.CREATED, MediaType.APPLICATION_JSON);
        MockServerHttpResponse second = call(HttpStatus.CREATED, MediaType.APPLICATION_JSON);

        assertThat(executions).hasValue(1);
        assertThat(first.getHeaders().getFirst(ChaosHeaders.IDEMPOTENCY_REPLAYED)).isNull();
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getHeaders().getFirst(ChaosHeaders.IDEMPOTENCY_REPLAYED)).isEqualTo("true");
        assertThat(second.getHeaders().getLocation()).isEqualTo(URI.create("/orders/1"));
        assertThat(second.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(second.getBodyAsString().block()).isEqualTo(first.getBodyAsString().block()).isEqualTo("part1-part2-1");
    }

    @Test
    void shouldNotRecordFailedResponse() {
        call(HttpStatus.INTERNAL_SERVER_ERROR, MediaType.APPLICATION_JSON);
        assertThat(call(HttpStatus.OK, MediaType.APPLICATION_JSON).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(executions).hasValue(2);
    }

    @Test
    void shouldFallBackToConflictForStreamingResponse() {
        call(HttpStatus.OK, MediaType.TEXT_EVENT_STREAM);
        assertThat(call(HttpStatus.OK, MediaType.TEXT_EVENT_STREAM).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void shouldFallBackToConflictForOversizedResponse() {
        properties.getIdempotent().getReplay().setMaxBodySize(DataSize.ofBytes(8));
        assertThat(call(HttpStatus.OK, MediaType.APPLICATION_JSON).getBodyAsString().block()).isEqualTo("part1-part2-1");
        assertThat(call(HttpStatus.OK, MediaType.APPLICATION_JSON).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private MockServerHttpResponse call(HttpStatus status, MediaType contentType) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/orders").header("Idempotency-Key", "k-1").build());
        filter.filter(exchange, ex -> Mono.defer(() -> {
            int n = executions.incrementAndGet();
            ex.getResponse().setStatusCode(status);
            ex.getResponse().getHeaders().setContentType(contentType);
            ex.getResponse().getHeaders().setLocation(URI.create("/orders/1"));
            return ex.getResponse().writeWith(Flux.just("part1-", "part2-", String.valueOf(n))
                    .map(text -> ex.getResponse().bufferFactory().wrap(text.getBytes(StandardCharsets.UTF_8))));
        })).block();
        return exchange.getResponse();
    }
}
