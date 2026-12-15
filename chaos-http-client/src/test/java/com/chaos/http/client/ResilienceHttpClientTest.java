package com.chaos.http.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.resilience.BulkheadFullException;
import com.chaos.core.resilience.CallTimeoutExceededException;
import com.chaos.core.resilience.CircuitBreakerOpenException;
import com.chaos.core.resilience.CircuitState;
import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.http.client.feign.ChaosResilientFeignClient;
import feign.Client;
import feign.Request;
import feign.RequestTemplate;
import feign.Response;
import feign.Target;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

/**
 * {@link ChaosResilientFeignClient} 与 {@link ResilientHttpRequestInterceptor} 单元测试。
 */
class ResilienceHttpClientTest {

    @Test
    void feignClientShouldOpenCircuitOn5xxAndIoExceptionsButIgnore4xx() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 4, 2, Duration.ofSeconds(10), 1, 0, null);
        ResilienceRegistry registry = new ResilienceRegistry("feign", policy);

        AtomicInteger statusToReturn = new AtomicInteger(404);
        AtomicInteger downstreamInvocations = new AtomicInteger();
        Client delegate = (request, options) -> {
            downstreamInvocations.incrementAndGet();
            int code = statusToReturn.get();
            if (code == -1) {
                throw new IOException("connection refused");
            }
            return Response.builder()
                    .status(code)
                    .reason("test")
                    .request(request)
                    .headers(Map.<String, Collection<String>>of())
                    .body("{}", StandardCharsets.UTF_8)
                    .build();
        };

        ChaosResilientFeignClient client = new ChaosResilientFeignClient(delegate, registry);
        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new Target.HardCodedTarget<>(Object.class, "order-service", "http://order-service"));
        Request request = Request.create(
                Request.HttpMethod.GET,
                "http://order-service/api/orders/1",
                Map.of(),
                null,
                StandardCharsets.UTF_8,
                template);

        // 4xx 响应不应触发断路器打开
        for (int i = 0; i < 3; i++) {
            Response resp = client.execute(request, new Request.Options());
            assertThat(resp.status()).isEqualTo(404);
        }
        assertThat(registry.guard("order-service").circuitBreaker().getState()).isEqualTo(CircuitState.CLOSED);

        // 连续 5xx 与 IOException 触发断路器打开并快速失败
        statusToReturn.set(503);
        assertThat(client.execute(request, new Request.Options()).status()).isEqualTo(503);
        statusToReturn.set(-1);
        assertThatThrownBy(() -> client.execute(request, new Request.Options()))
                .isInstanceOf(IOException.class);
        assertThat(registry.guard("order-service").circuitBreaker().getState()).isEqualTo(CircuitState.OPEN);

        int callsBeforeOpen = downstreamInvocations.get();
        assertThatThrownBy(() -> client.execute(request, new Request.Options()))
                .isInstanceOf(CircuitBreakerOpenException.class);
        assertThat(downstreamInvocations.get()).isEqualTo(callsBeforeOpen);
    }

    @Test
    void restClientInterceptorShouldEnforceCircuitAndBulkhead() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 2, 2, Duration.ofSeconds(10), 1, 1, null);
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy);
        ServiceHttpClients factory = new ServiceHttpClients(RestClient.builder(), registry);
        RestClient restClient = factory.forTimeouts(1000, 1000);
        java.util.List<org.springframework.http.client.ClientHttpRequestInterceptor> interceptors =
                new java.util.ArrayList<>();
        restClient.mutate().requestInterceptors(interceptors::addAll);
        assertThat(interceptors).singleElement().isInstanceOf(ResilientHttpRequestInterceptor.class);
        factory.close();

        ResilientHttpRequestInterceptor interceptor = new ResilientHttpRequestInterceptor(registry);
        MockClientHttpRequest req = new MockClientHttpRequest(HttpMethod.GET, "http://inventory-svc:8082/ping");

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<HttpStatus> first = pool.submit(() -> {
                var resp = interceptor.intercept(req, new byte[0], (r, b) -> {
                    entered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    MockClientHttpResponse mockResp = new MockClientHttpResponse(new byte[0], HttpStatus.OK);
                    mockResp.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    return mockResp;
                });
                return HttpStatus.valueOf(resp.getStatusCode().value());
            });

            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> interceptor.intercept(req, new byte[0],
                    (r, b) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK)))
                    .isInstanceOf(BulkheadFullException.class);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(HttpStatus.OK);
        }

        // 针对新主机：连续两次 502 达到 minimumNumberOfCalls=2 且失败率 100% -> 打开断路器
        MockClientHttpRequest cbReq = new MockClientHttpRequest(HttpMethod.GET, "http://payment-svc:8083/pay");
        for (int i = 0; i < 2; i++) {
            var resp = interceptor.intercept(cbReq, new byte[0],
                    (r, b) -> new MockClientHttpResponse(new byte[0], HttpStatus.BAD_GATEWAY));
            assertThat(resp.getStatusCode().value()).isEqualTo(502);
        }
        assertThatThrownBy(() -> interceptor.intercept(cbReq, new byte[0],
                (r, b) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK)))
                .isInstanceOf(CircuitBreakerOpenException.class);

        assertThat(List.of("ok")).hasSize(1);
    }

    @Test
    void restTemplateInterceptorShouldCloseResponseArrivingAfterTimeout() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 10, 10, Duration.ofSeconds(10), 1, 0, Duration.ofMillis(100));
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy);
        ResilientHttpRequestInterceptor interceptor = new ResilientHttpRequestInterceptor(registry);
        MockClientHttpRequest req = new MockClientHttpRequest(HttpMethod.GET, "http://slow-svc:8084/slow");

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        assertThatThrownBy(() -> interceptor.intercept(req, new byte[0], (r, b) -> {
            entered.countDown();
            awaitIgnoringInterrupt(release);
            return new MockClientHttpResponse(new byte[0], HttpStatus.OK) {
                @Override
                public void close() {
                    closed.countDown();
                    super.close();
                }
            };
        })).isInstanceOf(CallTimeoutExceededException.class);

        // 调用方已超时放弃，此时下游才返回：迟到的响应必须被关闭
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(closed.getCount()).isEqualTo(1);
        release.countDown();
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void restTemplateInterceptorShouldNotCloseResponseReturnedInTime() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 10, 10, Duration.ofSeconds(10), 1, 0, Duration.ofSeconds(5));
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy);
        ResilientHttpRequestInterceptor interceptor = new ResilientHttpRequestInterceptor(registry);
        MockClientHttpRequest req = new MockClientHttpRequest(HttpMethod.GET, "http://fast-svc:8085/fast");

        AtomicInteger closeCount = new AtomicInteger();
        var resp = interceptor.intercept(req, new byte[0], (r, b) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK) {
            @Override
            public void close() {
                closeCount.incrementAndGet();
                super.close();
            }
        });
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(closeCount.get()).isZero();
    }

    @Test
    void feignClientShouldCloseResponseArrivingAfterTimeout() throws Exception {
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 10, 10, Duration.ofSeconds(10), 1, 0, Duration.ofMillis(100));
        ResilienceRegistry registry = new ResilienceRegistry("feign", policy);

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        Client delegate = (request, options) -> {
            entered.countDown();
            awaitIgnoringInterrupt(release);
            ByteArrayInputStream stream = new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)) {
                @Override
                public void close() throws IOException {
                    closed.countDown();
                    super.close();
                }
            };
            return Response.builder()
                    .status(200)
                    .reason("ok")
                    .request(request)
                    .headers(Map.<String, Collection<String>>of())
                    .body(stream, 2)
                    .build();
        };
        ChaosResilientFeignClient client = new ChaosResilientFeignClient(delegate, registry);
        Request request = Request.create(
                Request.HttpMethod.GET,
                "http://slow-feign:8086/slow",
                Map.of(),
                null,
                StandardCharsets.UTF_8,
                null);

        assertThatThrownBy(() -> client.execute(request, new Request.Options()))
                .isInstanceOf(CallTimeoutExceededException.class);
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(closed.getCount()).isEqualTo(1);
        release.countDown();
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * 模拟不响应中断的阻塞 IO：超时后的 {@code cancel(true)} 无法让它提前返回。
     */
    private static void awaitIgnoringInterrupt(CountDownLatch latch) {
        boolean interrupted = false;
        while (true) {
            try {
                if (latch.await(10, TimeUnit.SECONDS)) {
                    break;
                }
                throw new IllegalStateException("latch not released");
            } catch (InterruptedException ex) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
