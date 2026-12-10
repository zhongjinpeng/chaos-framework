package com.chaos.web.reactive.idempotent;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.idempotent.support.InMemoryIdempotentRecordStore;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpResponse;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * 响应式幂等载荷指纹测试。
 */
class ReactiveIdempotentPayloadDigestTest {

    private final ChaosWebReactiveProperties properties = new ChaosWebReactiveProperties();

    private final AtomicInteger executions = new AtomicInteger();

    private final List<String> receivedBodies = new CopyOnWriteArrayList<>();

    ReactiveIdempotentPayloadDigestTest() {
        properties.getIdempotent().setIncludePayloadDigest(true);
    }

    /**
     * 同一个 key 换了请求体返回 422，相同请求体仍返回 409；下游读到的请求体与原始请求一致。
     */
    @Test
    void shouldRejectDifferentPayloadWith422AndKeepBodyForDownstream() {
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), false);

        assertThat(call(filter, "k1", "{\"sku\":\"A\"}", HttpStatus.OK).getStatusCode()).isEqualTo(HttpStatus.OK);
        MockServerHttpResponse mismatch = call(filter, "k1", "{\"sku\":\"B\"}", HttpStatus.OK);
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(mismatch.getBodyAsString().block()).contains("COMMON_IDEMPOTENT_PAYLOAD_MISMATCH");
        assertThat(call(filter, "k1", "{\"sku\":\"A\"}", HttpStatus.OK).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(executions).hasValue(1);
        assertThat(receivedBodies).containsExactly("{\"sku\":\"A\"}");
    }

    /**
     * 不超过摘要上限的大请求体完整参与摘要，下游仍能按原顺序读到完整请求体。
     */
    @Test
    void shouldPassLargeBodyThroughIntact() {
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), false);
        StringBuilder large = new StringBuilder();
        while (large.length() < 64 * 1024 * 3) {
            large.append("0123456789abcdef");
        }
        String body = "{\"data\":\"" + large + "\"}";

        assertThat(call(filter, "k-large", body, HttpStatus.OK).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(receivedBodies).containsExactly(body);
    }

    /**
     * 超过摘要上限的请求体明确返回 413，不执行业务，也不只对前缀求摘要。
     */
    @Test
    void shouldRejectBodyExceedingDigestLimit() {
        properties.getIdempotent().setMaxPayloadDigestSize(org.springframework.util.unit.DataSize.ofBytes(16));
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), false);

        assertThat(call(filter, "k-too-large", "{\"data\":\"0123456789abcdef\"}", HttpStatus.OK).getStatusCode())
                .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(executions).hasValue(0);
    }

    /**
     * 首次请求失败时同时清理指纹，修正载荷后可以用同一个 key 重试。
     */
    @Test
    void shouldAllowRetryWithDifferentPayloadAfterFailure() {
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), false);

        call(filter, "k-retry", "{\"sku\":\"bad\"}", HttpStatus.BAD_REQUEST);
        assertThat(call(filter, "k-retry", "{\"sku\":\"A\"}", HttpStatus.OK).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(executions).hasValue(2);
    }

    /**
     * 开启回放时：相同载荷回放首次响应，不同载荷返回 422 而不是回放另一份载荷的响应。
     */
    @Test
    void shouldNotReplayResponseForDifferentPayload() {
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), true);

        call(filter, "k-replay", "{\"sku\":\"A\"}", HttpStatus.CREATED);
        assertThat(call(filter, "k-replay", "{\"sku\":\"B\"}", HttpStatus.CREATED).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        MockServerHttpResponse replayed = call(filter, "k-replay", "{\"sku\":\"A\"}", HttpStatus.CREATED);
        assertThat(replayed.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replayed.getHeaders().getFirst("Idempotency-Replayed")).isEqualTo("true");
        assertThat(executions).hasValue(1);
    }

    /**
     * 表单请求按表单参数计算指纹，下游仍能读取表单。
     */
    @Test
    void shouldFingerprintFormData() {
        ReactiveIdempotentWebFilter filter = filter(new InMemoryReactiveIdempotentRepository(100), false);
        List<String> forms = new CopyOnWriteArrayList<>();
        assertThat(callForm(filter, "sku=A", forms).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(callForm(filter, "sku=B", forms).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(callForm(filter, "sku=A", forms).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(forms).containsExactly("A");
    }

    /**
     * 回归：并发重复请求恰好落在"首个请求已占位、指纹标记尚未写入"的窗口内时，必须返回 409 而不是 422。
     */
    @Test
    void concurrentDuplicateBetweenLockAndFingerprintWriteShouldGet409() {
        Sinks.Empty<Void> resume = Sinks.empty();
        AtomicBoolean pausedOnce = new AtomicBoolean();
        InMemoryReactiveIdempotentRepository pausing = new InMemoryReactiveIdempotentRepository(100) {
            @Override
            public Mono<Void> save(String key, Duration ttl) {
                if (key.contains(ReactiveIdempotentWebFilter.FINGERPRINT_SEGMENT) && pausedOnce.compareAndSet(false, true)) {
                    return resume.asMono().then(super.save(key, ttl));
                }
                return super.save(key, ttl);
            }
        };
        ReactiveIdempotentWebFilter filter = filter(pausing, false);

        MockServerWebExchange first = exchange("k-race", "{\"sku\":\"A\"}");
        AtomicBoolean firstDone = new AtomicBoolean();
        filter.filter(first, handler(HttpStatus.OK)).doOnSuccess(ignored -> firstDone.set(true)).subscribe();
        assertThat(pausedOnce).isTrue();
        assertThat(firstDone).isFalse();

        assertThat(call(filter, "k-race", "{\"sku\":\"A\"}", HttpStatus.OK).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(call(filter, "k-race", "{\"sku\":\"B\"}", HttpStatus.OK).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);

        resume.tryEmitEmpty();
        assertThat(firstDone).isTrue();
        assertThat(first.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(executions).hasValue(1);
    }

    private ReactiveIdempotentWebFilter filter(ReactiveIdempotentRepository repository, boolean replay) {
        properties.getIdempotent().getReplay().setEnabled(replay);
        return new ReactiveIdempotentWebFilter(properties, repository, null, null,
                replay ? new InMemoryIdempotentRecordStore(100) : null);
    }

    private MockServerHttpResponse call(ReactiveIdempotentWebFilter filter, String key, String body, HttpStatus status) {
        MockServerWebExchange exchange = exchange(key, body);
        filter.filter(exchange, handler(status)).block(Duration.ofSeconds(5));
        return exchange.getResponse();
    }

    private static MockServerWebExchange exchange(String key, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        // 按 8 KiB 切块，模拟网络分片到达的请求体
        List<DataBuffer> chunks = new java.util.ArrayList<>();
        for (int offset = 0; offset < bytes.length; offset += 8192) {
            int length = Math.min(8192, bytes.length - offset);
            byte[] chunk = new byte[length];
            System.arraycopy(bytes, offset, chunk, 0, length);
            chunks.add(DefaultDataBufferFactory.sharedInstance.wrap(chunk));
        }
        return MockServerWebExchange.from(MockServerHttpRequest.post("/orders")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Flux.fromIterable(chunks)));
    }

    private org.springframework.web.server.WebFilterChain handler(HttpStatus status) {
        return ex -> DataBufferUtils.join(ex.getRequest().getBody())
                .map(buffer -> {
                    String text = buffer.toString(StandardCharsets.UTF_8);
                    DataBufferUtils.release(buffer);
                    return text;
                })
                .defaultIfEmpty("")
                .flatMap(text -> {
                    executions.incrementAndGet();
                    if (status.is2xxSuccessful()) {
                        receivedBodies.add(text);
                    }
                    return respond(ex, status);
                });
    }

    private MockServerHttpResponse callForm(ReactiveIdempotentWebFilter filter, String form, List<String> forms) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/orders")
                .header("Idempotency-Key", "k-form")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form));
        filter.filter(exchange, ex -> ex.getFormData().flatMap(data -> {
            forms.add(data.getFirst("sku"));
            return respond(ex, HttpStatus.OK);
        })).block(Duration.ofSeconds(5));
        return exchange.getResponse();
    }

    private static Mono<Void> respond(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return exchange.getResponse().writeWith(Mono.just(
                exchange.getResponse().bufferFactory().wrap("{}".getBytes(StandardCharsets.UTF_8))));
    }
}
