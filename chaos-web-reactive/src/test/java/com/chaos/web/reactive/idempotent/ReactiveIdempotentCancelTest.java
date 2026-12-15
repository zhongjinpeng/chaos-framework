package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * 响应式幂等占位在请求取消时的释放测试。
 */
class ReactiveIdempotentCancelTest {

    private final ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();

    private final InMemoryReactiveIdempotentRepository repository = new InMemoryReactiveIdempotentRepository(100);

    private final ReactiveIdempotentWebFilter filter = new ReactiveIdempotentWebFilter(properties, repository, null);

    @Test
    void shouldReleaseKeyWhenRequestIsCancelledBeforeCompletion() {
        AtomicInteger executions = new AtomicInteger();

        // 客户端断开：业务尚未完成即收到取消信号
        StepVerifier.create(filter.filter(exchange(), ex -> {
                    executions.incrementAndGet();
                    return Mono.never();
                }))
                .thenAwait(Duration.ofMillis(10))
                .thenCancel()
                .verify(Duration.ofSeconds(5));

        MockServerWebExchange retry = exchange();
        filter.filter(retry, ex -> {
            executions.incrementAndGet();
            ex.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        }).block(Duration.ofSeconds(5));

        assertThat(executions).hasValue(2);
        assertThat(retry.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void shouldKeepKeyWhenCancelledAfterSuccess() {
        filter.filter(exchange(), ex -> {
            ex.getResponse().setStatusCode(HttpStatus.OK);
            return Mono.empty();
        }).block(Duration.ofSeconds(5));

        MockServerWebExchange duplicate = exchange();
        filter.filter(duplicate, ex -> Mono.empty()).block(Duration.ofSeconds(5));

        assertThat(duplicate.getResponse().getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(
                MockServerHttpRequest.post("/orders").header("Idempotency-Key", "cancel-1").build());
    }
}
