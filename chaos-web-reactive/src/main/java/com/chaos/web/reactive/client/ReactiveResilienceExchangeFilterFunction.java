package com.chaos.web.reactive.client;

import com.chaos.core.resilience.BulkheadFullException;
import com.chaos.core.resilience.CallTimeoutExceededException;
import com.chaos.core.resilience.CircuitBreakerOpenException;
import com.chaos.core.resilience.ResiliencePolicy;
import com.chaos.core.resilience.ResilienceRegistry;
import com.chaos.core.resilience.SemaphoreBulkhead;
import com.chaos.core.resilience.SlidingWindowCircuitBreaker;
import java.net.URI;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * {@code WebClient} 出站断路器、并发舱壁与调用超时保护过滤器。
 *
 * <p>按目标主机（{@code host[:port]}）从 {@link ResilienceRegistry} 获取独立的断路器与并发舱壁：</p>
 * <ul>
 *     <li>舱壁满载时立即返回 {@link BulkheadFullException} 错误信号；</li>
 *     <li>断路器打开时立即返回 {@link CircuitBreakerOpenException} 错误信号；</li>
 *     <li>配置 {@code callTimeout} 时对非 SSE 长连接请求施加超时预算，超时抛出 {@link CallTimeoutExceededException}；</li>
 *     <li>{@code 5xx} 响应、网络异常和超时计入失败率，{@code 4xx} 客户端业务错误计为成功响应不误触熔断。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveResilienceExchangeFilterFunction implements ExchangeFilterFunction {

    private final ResilienceRegistry registry;

    /**
     * 创建响应式 {@code WebClient} 弹性保护过滤器。
     *
     * @param registry 断路器与并发舱壁注册中心
     */
    public ReactiveResilienceExchangeFilterFunction(ResilienceRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
    }

    /**
     * 返回关联的弹性策略注册中心。
     *
     * @return 弹性策略注册中心
     */
    public ResilienceRegistry registry() {
        return registry;
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.defer(() -> {
            String resource = resolveTargetResource(request.url());
            ResilienceRegistry.ResourceGuard guard = registry.guard(resource);
            SemaphoreBulkhead bulkhead = guard.bulkhead();
            if (bulkhead != null && !bulkhead.tryAcquire()) {
                registry.recordCall("bulkhead-full");
                return Mono.error(new BulkheadFullException(resource, bulkhead.getMaxConcurrentCalls()));
            }
            SlidingWindowCircuitBreaker breaker = guard.circuitBreaker();
            if (!breaker.tryAcquirePermission()) {
                if (bulkhead != null) {
                    bulkhead.release();
                }
                registry.recordCall("circuit-open");
                return Mono.error(new CircuitBreakerOpenException(resource));
            }

            AtomicBoolean outcomeRecorded = new AtomicBoolean(false);
            ResiliencePolicy policy = guard.policy();
            Mono<ClientResponse> exchangeMono = next.exchange(request);
            if (policy.hasTimeout() && !isEventStream(request)) {
                exchangeMono = exchangeMono.timeout(policy.callTimeout())
                        .onErrorMap(TimeoutException.class,
                                ex -> new CallTimeoutExceededException(resource, policy.callTimeout(), ex));
            }

            return exchangeMono
                    .doOnNext(response -> {
                        if (outcomeRecorded.compareAndSet(false, true)) {
                            if (response.statusCode().is5xxServerError()) {
                                breaker.onFailure();
                                registry.recordCall("failure");
                            } else {
                                breaker.onSuccess();
                                registry.recordCall("success");
                            }
                        }
                    })
                    .doOnError(ex -> {
                        if (outcomeRecorded.compareAndSet(false, true)) {
                            if (ex instanceof CallTimeoutExceededException) {
                                breaker.onFailure();
                                registry.recordCall("timeout");
                            } else if (countsAsServerFailure(ex)) {
                                breaker.onFailure();
                                registry.recordCall("failure");
                            } else {
                                breaker.onSuccess();
                                registry.recordCall("success");
                            }
                        }
                    })
                    .doFinally(signal -> {
                        if (outcomeRecorded.compareAndSet(false, true)) {
                            breaker.releasePermission();
                            registry.recordCall("cancelled");
                        }
                        if (bulkhead != null) {
                            bulkhead.release();
                        }
                    });
        });
    }

    static String resolveTargetResource(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getHost().isBlank()) {
            return "webclient-default";
        }
        return uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
    }

    private static boolean isEventStream(ClientRequest request) {
        String accept = request.headers().getFirst(HttpHeaders.ACCEPT);
        return accept != null && accept.contains(MediaType.TEXT_EVENT_STREAM_VALUE);
    }

    private static boolean countsAsServerFailure(Throwable ex) {
        if (ex instanceof WebClientResponseException responseEx) {
            return responseEx.getStatusCode().is5xxServerError();
        }
        return true;
    }
}
