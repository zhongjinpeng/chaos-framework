package com.chaos.web.reactive.filter;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.core.net.ForwardedClientIpResolver;
import com.chaos.core.ratelimit.support.InMemoryRateLimiter;
import com.chaos.trace.RequestTiming;
import com.chaos.trace.TracePropagationContext;
import com.chaos.trace.log.MdcKeys;
import com.chaos.web.reactive.idempotent.IdempotentRepositoryReactiveAdapter;
import com.chaos.web.reactive.ratelimit.RateLimiterReactiveAdapter;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.context.ContextRegistry;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Hooks;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * 响应式 Trace / 灰度标签 / W3C 传播 / MDC 桥接、访问日志与分布式限流幂等桥接器测试。
 */
class ReactiveTraceAndAccessLogTest {

    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @BeforeAll
    static void enableContextPropagation() {
        ReactiveMdcContextPropagation.install();
    }

    @AfterAll
    static void disableContextPropagation() {
        Hooks.disableAutomaticContextPropagation();
        ContextRegistry.getInstance().removeThreadLocalAccessor(ReactiveMdcContext.KEY);
    }

    /**
     * 业务在非 Reactor 线程（如第三方客户端回调线程池）完成 Future 后，后续算子与日志仍能读到本请求的 MDC，
     * 且执行线程不会遗留请求 MDC。
     */
    @Test
    void shouldRestoreMdcAfterHopOntoNonReactorThread() throws Exception {
        ReactiveTraceWebFilter filter = new ReactiveTraceWebFilter("reactive-billing");
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/bills").header(ChaosHeaders.TRACEPARENT, TRACEPARENT).build());
        ExecutorService foreign = Executors.newSingleThreadExecutor();
        AtomicReference<String> traceAfterHop = new AtomicReference<>();
        AtomicReference<String> threadAfterHop = new AtomicReference<>();
        try {
            filter.filter(exchange, ex -> Mono.fromFuture(CompletableFuture.supplyAsync(() -> {
                                sleepQuietly();
                                return "remote";
                            }, foreign))
                            .map(value -> {
                                threadAfterHop.set(Thread.currentThread().getName());
                                traceAfterHop.set(MDC.get(MdcKeys.TRACE_ID));
                                return value;
                            })
                            .then())
                    .block(Duration.ofSeconds(5));
            AtomicReference<String> leaked = new AtomicReference<>("unset");
            foreign.submit(() -> leaked.set(MDC.get(MdcKeys.TRACE_ID))).get(5, TimeUnit.SECONDS);

            assertThat(threadAfterHop.get()).doesNotStartWith("main");
            assertThat(traceAfterHop).hasValue("4bf92f3577b34da6a3ce929d0e0e4736");
            assertThat(leaked.get()).isNull();
        } finally {
            foreign.shutdownNow();
        }
    }

    private static void sleepQuietly() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void shouldJoinAllForwardedForHeaderLinesWhenResolvingClientIp() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/bills")
                        .remoteAddress(new InetSocketAddress("10.1.2.3", 8080))
                        .header(ChaosHeaders.X_FORWARDED_FOR, "6.6.6.6")
                        .header(ChaosHeaders.X_FORWARDED_FOR, "198.51.100.7")
                        .build());

        // 客户端伪造的第一行不能生效，可信代理追加的第二行才是真实来源
        assertThat(ReactiveForwardedRequests.clientIp(exchange, new ForwardedClientIpResolver(List.of("10.0.0.0/8"))))
                .isEqualTo("198.51.100.7");
    }

    @Test
    void shouldBridgeGrayTagW3cHeadersAndMdcAcrossReactiveSignalsAndCleanUp() {
        ReactiveTraceWebFilter filter = new ReactiveTraceWebFilter(
                "reactive-billing",
                new ForwardedClientIpResolver(List.of("10.0.0.0/8")),
                true,
                false);

        MockServerWebExchange trustedExchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/bills")
                        .remoteAddress(new InetSocketAddress("10.1.2.3", 8080))
                        .header(ChaosHeaders.TRACEPARENT, TRACEPARENT)
                        .header(ChaosHeaders.TRACESTATE, "chaos=1")
                        .header(ChaosHeaders.BAGGAGE, "region=cn-east")
                        .header(ChaosHeaders.TENANT_ID, "tenant-a")
                        .header(ChaosHeaders.USER_ID, "user-a")
                        .header(ChaosHeaders.GRAY_TAG, "canary-blue")
                        .build());

        AtomicReference<String> mdcTrace = new AtomicReference<>();
        AtomicReference<String> mdcGray = new AtomicReference<>();
        AtomicReference<String> mdcTenant = new AtomicReference<>();
        AtomicReference<TracePropagationContext> observedPropagation = new AtomicReference<>();

        filter.filter(trustedExchange, ex -> Mono.fromCallable(() -> {
                            mdcTrace.set(MDC.get(MdcKeys.TRACE_ID));
                            mdcGray.set(MDC.get(MdcKeys.GRAY_TAG));
                            mdcTenant.set(MDC.get(MdcKeys.TENANT_ID));
                            return "done";
                        })
                        .subscribeOn(Schedulers.boundedElastic())
                        .doOnNext(ignored -> {
                            assertThat(MDC.get(MdcKeys.GRAY_TAG)).isEqualTo("canary-blue");
                            assertThat(MDC.get(MdcKeys.USER_ID)).isEqualTo("user-a");
                        })
                        .then(ReactiveRequestContext.currentPropagation())
                        .doOnNext(observedPropagation::set)
                        .then())
                .block();

        assertThat(mdcTrace).hasValue("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(mdcGray).hasValue("canary-blue");
        assertThat(mdcTenant).hasValue("tenant-a");
        assertThat(observedPropagation.get().traceState()).isEqualTo("chaos=1");
        assertThat(observedPropagation.get().baggage()).isEqualTo("region=cn-east");
        assertThat(trustedExchange.getResponse().getHeaders().getFirst(ChaosHeaders.TRACESTATE)).isEqualTo("chaos=1");
        assertThat(trustedExchange.getResponse().getHeaders().getFirst(ChaosHeaders.TRACEPARENT))
                .startsWith("00-4bf92f3577b34da6a3ce929d0e0e4736-");
        assertThat(MDC.get(MdcKeys.TRACE_ID)).isNull();
        assertThat(MDC.get(MdcKeys.GRAY_TAG)).isNull();

        // 非可信直连请求默认丢弃 X-Gray-Tag；开启 trustGrayHeader 时采信
        MockServerWebExchange untrustedEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/bills")
                        .remoteAddress(new InetSocketAddress("203.0.113.8", 9000))
                        .header(ChaosHeaders.GRAY_TAG, "forged-gray")
                        .build());
        filter.filter(untrustedEx, ex -> Mono.empty()).block();
        assertThat(ReactiveRequestContext.fromExchange(untrustedEx).grayTag()).isEmpty();

        ReactiveTraceWebFilter explicitGrayFilter = new ReactiveTraceWebFilter(
                "reactive-billing", new ForwardedClientIpResolver(), false, true);
        MockServerWebExchange directGrayEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/bills")
                        .header(ChaosHeaders.GRAY_TAG, "v2")
                        .build());
        explicitGrayFilter.filter(directGrayEx, ex -> Mono.empty()).block();
        assertThat(ReactiveRequestContext.fromExchange(directGrayEx).grayTag()).isEqualTo("v2");
    }

    @Test
    void shouldWriteAlignedRequestTimingAccessLogAndSkipActuator() {
        Logger logger = (Logger) LoggerFactory.getLogger("ACCESS_LOG");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ReactiveTraceWebFilter traceFilter = new ReactiveTraceWebFilter(
                    "reactive-order", new ForwardedClientIpResolver(), false, true);
            ReactiveAccessLogWebFilter accessLogFilter = new ReactiveAccessLogWebFilter("reactive-order", "prod");

            MockServerWebExchange apiEx = MockServerWebExchange.from(
                    MockServerHttpRequest.post("/api/orders")
                            .header(ChaosHeaders.REQUEST_ID, "req-100")
                            .header(ChaosHeaders.GRAY_TAG, "g1")
                            .build());
            traceFilter.filter(apiEx, ex1 -> accessLogFilter.filter(ex1, ex2 -> {
                RequestTiming timing = ex2.getAttribute(RequestTiming.ATTRIBUTE_NAME);
                timing.record("db", 2_000_000L);
                ex2.getResponse().setStatusCode(HttpStatus.CREATED);
                return Mono.empty();
            })).block();

            MockServerWebExchange healthEx = MockServerWebExchange.from(
                    MockServerHttpRequest.get("/actuator/health").build());
            accessLogFilter.filter(healthEx, ex -> Mono.empty()).block();

            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getFormattedMessage())
                    .contains("event=request_timing")
                    .contains("env=prod")
                    .contains("service=reactive-order")
                    .contains("method=POST")
                    .contains("path=/api/orders")
                    .contains("status=201")
                    .contains("request_id=req-100")
                    .contains("slowest_stage=db");
            assertThat(event.getMDCPropertyMap()).containsEntry(MdcKeys.GRAY_TAG, "g1");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void shouldAdaptCoreRateLimiterAndIdempotentRepositoryNonBlockingly() {
        InMemoryRateLimiter coreLimiter = new InMemoryRateLimiter(100);
        RateLimiterReactiveAdapter rlAdapter = new RateLimiterReactiveAdapter(coreLimiter);
        assertThat(rlAdapter.delegate()).isSameAs(coreLimiter);

        StepVerifier.create(rlAdapter.tryAcquire("k1", 1)).expectNext(true).verifyComplete();
        StepVerifier.create(rlAdapter.tryAcquire("k1", 1)).expectNext(false).verifyComplete();
        StepVerifier.create(rlAdapter.tryAcquire("k1", 0)).expectNext(false).verifyComplete();

        InMemoryIdempotentRepository coreRepo = new InMemoryIdempotentRepository(100);
        IdempotentRepositoryReactiveAdapter idemAdapter = new IdempotentRepositoryReactiveAdapter(coreRepo);
        assertThat(idemAdapter.delegate()).isSameAs(coreRepo);

        StepVerifier.create(idemAdapter.saveIfAbsent("id-1", Duration.ofMinutes(1))).expectNext(true).verifyComplete();
        StepVerifier.create(idemAdapter.saveIfAbsent("id-1", Duration.ofMinutes(1))).expectNext(false).verifyComplete();
        StepVerifier.create(idemAdapter.remove("id-1")).verifyComplete();
        StepVerifier.create(idemAdapter.saveIfAbsent("id-1", Duration.ofMinutes(1))).expectNext(true).verifyComplete();
    }
}
