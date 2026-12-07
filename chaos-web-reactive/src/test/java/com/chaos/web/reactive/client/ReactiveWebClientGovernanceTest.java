package com.chaos.web.reactive.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.BizException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.RecordingChaosMetrics;
import com.chaos.core.resilience.BulkheadFullException;
import com.chaos.core.resilience.CallTimeoutExceededException;
import com.chaos.core.resilience.CircuitBreakerOpenException;
import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.core.result.DefaultApiResult;
import com.chaos.trace.TracePropagationContext;
import com.chaos.trace.W3cTraceContext;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

/**
 * {@code WebClient} 出站上下文透传、熔断/舱壁/超时保护及 {@code ApiResult} 解包工具单元测试。
 */
class ReactiveWebClientGovernanceTest {

    @Test
    void shouldPropagateTraceTenantUserAndGrayHeadersFromReactorContext() {
        AtomicReference<ClientRequest> captured = new AtomicReference<>();
        ExchangeFunction stubExchange = request -> {
            captured.set(request);
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body("{\"code\":\"0\",\"message\":\"success\",\"data\":\"pong\",\"timestamp\":1}")
                    .build());
        };

        WebClient client = WebClient.builder()
                .exchangeFunction(stubExchange)
                .filter(new ReactiveTraceExchangeFilterFunction())
                .build();

        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String parentSpanId = "00f067aa0ba902b7";
        RequestContextSnapshot snapshot = new RequestContextSnapshot(
                traceId, parentSpanId, "tenant-9", "user-42", "checkout-svc", "canary-a");
        TracePropagationContext propagation = new TracePropagationContext(
                W3cTraceContext.from(traceId, parentSpanId, "01").orElseThrow(),
                "vendor=chaos",
                "env=staging");

        Mono<String> call = ReactiveApiResults.retrieve(
                        client.get().uri("http://order-service/api/ping"),
                        String.class)
                .contextWrite(ctx -> ctx
                        .put(RequestContextSnapshot.class, snapshot)
                        .put(TracePropagationContext.class, propagation));

        StepVerifier.create(call).expectNext("pong").verifyComplete();

        HttpHeaders headers = captured.get().headers();
        assertThat(headers.getFirst(ChaosHeaders.TRACE_ID)).isEqualTo(traceId);
        assertThat(headers.getFirst(ChaosHeaders.SPAN_ID)).hasSize(16).isNotEqualTo(parentSpanId);
        assertThat(headers.getFirst(ChaosHeaders.TRACEPARENT)).startsWith("00-" + traceId + "-");
        assertThat(headers.getFirst(ChaosHeaders.TRACESTATE)).isEqualTo("vendor=chaos");
        assertThat(headers.getFirst(ChaosHeaders.BAGGAGE)).isEqualTo("env=staging");
        assertThat(headers.getFirst(ChaosHeaders.TENANT_ID)).isEqualTo("tenant-9");
        assertThat(headers.getFirst(ChaosHeaders.USER_ID)).isEqualTo("user-42");
        assertThat(headers.getFirst(ChaosHeaders.GRAY_TAG)).isEqualTo("canary-a");
    }

    @Test
    void shouldEnforceCircuitBreakerBulkheadAndCallTimeoutOnWebClient() {
        RecordingChaosMetrics metrics = new RecordingChaosMetrics();
        ResiliencePolicy policy = new ResiliencePolicy(
                50, 2, 2, Duration.ofSeconds(30), 1, 1, Duration.ofMillis(80));
        ResilienceRegistry registry = new ResilienceRegistry("http-client", policy, Map.of(), metrics);
        ReactiveResilienceExchangeFilterFunction filter = new ReactiveResilienceExchangeFilterFunction(registry);
        assertThat(filter.registry()).isSameAs(registry);

        // 1. 4xx 业务响应不触发熔断
        WebClient client4xx = WebClient.builder()
                .exchangeFunction(req -> Mono.just(ClientResponse.create(HttpStatus.BAD_REQUEST).build()))
                .filter(filter)
                .build();
        for (int i = 0; i < 3; i++) {
            StepVerifier.create(client4xx.get().uri("http://user-service/users/1").exchangeToMono(
                            resp -> Mono.just(resp.statusCode())))
                    .expectNext(HttpStatus.BAD_REQUEST)
                    .verifyComplete();
        }

        // 2. 连续 5xx 触发断路器打开（CircuitBreakerOpenException）
        WebClient client5xx = WebClient.builder()
                .exchangeFunction(req -> Mono.just(ClientResponse.create(HttpStatus.INTERNAL_SERVER_ERROR).build()))
                .filter(filter)
                .build();
        StepVerifier.create(client5xx.get().uri("http://inventory-service/stock").exchangeToMono(
                        resp -> Mono.just(resp.statusCode())))
                .expectNext(HttpStatus.INTERNAL_SERVER_ERROR)
                .verifyComplete();
        StepVerifier.create(client5xx.get().uri("http://inventory-service/stock").exchangeToMono(
                        resp -> Mono.just(resp.statusCode())))
                .expectNext(HttpStatus.INTERNAL_SERVER_ERROR)
                .verifyComplete();
        StepVerifier.create(client5xx.get().uri("http://inventory-service/stock").exchangeToMono(
                        resp -> Mono.just(resp.statusCode())))
                .expectError(CircuitBreakerOpenException.class)
                .verify();

        // 3. 并发舱壁上限为 1：在途未释放时第 2 个并发调用立即触发 BulkheadFullException
        Sinks.One<ClientResponse> pending = Sinks.one();
        ResilienceRegistry bulkheadRegistry = new ResilienceRegistry(
                "http-client",
                new ResiliencePolicy(50, 10, 10, Duration.ofSeconds(10), 2, 1, null),
                Map.of(),
                metrics);
        WebClient slowClient = WebClient.builder()
                .exchangeFunction(req -> pending.asMono())
                .filter(new ReactiveResilienceExchangeFilterFunction(bulkheadRegistry))
                .build();
        var inFlight = slowClient.get().uri("http://payment-service/pay")
                .exchangeToMono(resp -> Mono.just(resp.statusCode()))
                .subscribe();
        try {
            StepVerifier.create(slowClient.get().uri("http://payment-service/pay")
                            .exchangeToMono(resp -> Mono.just(resp.statusCode())))
                    .expectError(BulkheadFullException.class)
                    .verify();
        } finally {
            inFlight.dispose();
        }

        // 4. 调用超时预算触发 CallTimeoutExceededException
        WebClient timeoutClient = WebClient.builder()
                .exchangeFunction(req -> Mono.delay(Duration.ofSeconds(2))
                        .map(ignored -> ClientResponse.create(HttpStatus.OK).build()))
                .filter(filter)
                .build();
        StepVerifier.create(timeoutClient.get().uri("http://shipping-service/quote")
                        .exchangeToMono(resp -> Mono.just(resp.statusCode())))
                .expectError(CallTimeoutExceededException.class)
                .verify();

        assertThat(metrics.recorded()).contains(
                ChaosMeterNames.RESILIENCE_CALLS + "{source,http-client,outcome,circuit-open}",
                ChaosMeterNames.RESILIENCE_CALLS + "{source,http-client,outcome,bulkhead-full}",
                ChaosMeterNames.RESILIENCE_CALLS + "{source,http-client,outcome,timeout}");
    }

    @Test
    void shouldUnwrapApiResultAndTranslateRemoteErrorsAndCoverClientProperties() {
        StepVerifier.create(ReactiveApiResults.unwrap(Mono.just(new DefaultApiResult<>("0", "ok", 42, "", 1L))))
                .expectNext(42)
                .verifyComplete();

        StepVerifier.create(ReactiveApiResults.unwrap(
                        Mono.just(new DefaultApiResult<>("ORDER_CLOSED", "order already closed", null, "", 1L))))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(BizException.class);
                    assertThat(((BizException) ex).errorCode().code()).isEqualTo("ORDER_CLOSED");
                })
                .verify();

        WebClient listClient = WebClient.builder()
                .exchangeFunction(req -> {
                    if (req.url().getPath().endsWith("/err")) {
                        return Mono.just(ClientResponse.create(HttpStatus.UNPROCESSABLE_ENTITY)
                                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                                .body("{\"code\":\"STOCK_SHORTAGE\",\"message\":\"insufficient stock\"}")
                                .build());
                    }
                    return Mono.just(ClientResponse.create(HttpStatus.OK)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body("{\"code\":\"0\",\"message\":\"ok\",\"data\":[\"A\",\"B\"]}")
                            .build());
                })
                .build();

        StepVerifier.create(ReactiveApiResults.retrieve(
                        listClient.get().uri("http://mall-service/items"),
                        new ParameterizedTypeReference<List<String>>() { }))
                .expectNext(List.of("A", "B"))
                .verifyComplete();

        StepVerifier.create(ReactiveApiResults.retrieve(
                        listClient.get().uri("http://mall-service/err"),
                        String.class))
                .expectErrorSatisfies(ex -> assertThat(((BizException) ex).errorCode().code())
                        .isEqualTo("STOCK_SHORTAGE"))
                .verify();

        ChaosWebReactiveProperties props = new ChaosWebReactiveProperties();
        props.setSecurity(null);
        props.setClient(null);
        props.getSecurity().setJwt(null);
        props.getSecurity().setOpaqueToken(null);
        props.getSecurity().setTokenType(null);
        props.getSecurity().setPermitAll(null);
        props.getClient().setResilience(null);
        props.getClient().getResilience().setWaitDurationInOpenState(null);
        assertThat(props.getSecurity().getTokenType()).isEqualTo(ChaosWebReactiveProperties.TokenType.JWT);
        assertThat(props.getClient().getResilience().toPolicy()).isNotNull();
    }
}
