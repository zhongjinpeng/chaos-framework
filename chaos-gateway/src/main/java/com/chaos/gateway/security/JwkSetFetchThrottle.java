package com.chaos.gateway.security;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * JWK Set 拉取节流：给 {@code NimbusReactiveJwtDecoder} 使用的 {@link WebClient} 加上最短拉取间隔、并发合并与超时。
 *
 * <p>Nimbus 的响应式 JWK 源在缓存里找不到令牌的 {@code kid} 时会无条件重新拉取 JWK Set，没有冷却：攻击者发送 kid 随机的伪造
 * JWT，每个请求都会变成一次对授权服务器的请求；默认 {@code WebClient} 也没有响应超时，JWKS 端点挂起时鉴权请求会无限等待。</p>
 *
 * <p>节流后：距上次成功拉取不足最短间隔时直接返回上次的 JWK Set（未知 kid 的令牌照常按签名无效返回 401）；距上次失败不足最短间隔时
 * 直接失败（调用方按基础设施故障返回 503）；同一时刻的多个拉取合并为一次；单次拉取超过超时时间即失败。</p>
 *
 * <p>与 {@code chaos-web-reactive} 中的同名类保持一致；网关不依赖该模块，因此各自持有一份。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
final class JwkSetFetchThrottle implements ExchangeFilterFunction {

    /**
     * 默认最短拉取间隔，与 Nimbus 同步 JWK 源的默认限频一致。
     */
    static final Duration DEFAULT_MIN_INTERVAL = Duration.ofSeconds(30);

    /**
     * 默认单次拉取超时。
     */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    private final long minIntervalNanos;

    private final Duration timeout;

    private final LongSupplier nanoClock;

    private volatile Fetched lastSuccess;

    private volatile long lastFailureAt;

    private volatile boolean failedBefore;

    private Mono<Fetched> inFlight;

    /**
     * 使用默认间隔与超时创建。
     */
    JwkSetFetchThrottle() {
        this(DEFAULT_MIN_INTERVAL, DEFAULT_TIMEOUT, System::nanoTime);
    }

    JwkSetFetchThrottle(Duration minInterval, Duration timeout, LongSupplier nanoClock) {
        this.minIntervalNanos = Objects.requireNonNull(minInterval, "minInterval must not be null").toNanos();
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock must not be null");
    }

    /**
     * 创建带节流的 {@link WebClient}，供 {@code NimbusReactiveJwtDecoder.withJwkSetUri(...).webClient(...)} 使用。
     *
     * @return WebClient
     */
    static WebClient webClient() {
        return WebClient.builder().filter(new JwkSetFetchThrottle()).build();
    }

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return Mono.defer(() -> {
            long now = nanoClock.getAsLong();
            Fetched success = lastSuccess;
            if (success != null && now - success.fetchedAt() < minIntervalNanos) {
                return Mono.just(success.toResponse());
            }
            if (failedBefore && now - lastFailureAt < minIntervalNanos) {
                return Mono.error(new IllegalStateException(
                        "JWK set fetch failed recently, retrying after the minimum interval"));
            }
            return shared(request, next).map(Fetched::toResponse);
        });
    }

    private synchronized Mono<Fetched> shared(ClientRequest request, ExchangeFunction next) {
        if (inFlight != null) {
            return inFlight;
        }
        Mono<Fetched> fetch = next.exchange(request)
                .flatMap(response -> response.statusCode().is2xxSuccessful()
                        ? response.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .map(body -> new Fetched(body, response.headers().contentType()
                                        .orElse(MediaType.APPLICATION_JSON), nanoClock.getAsLong()))
                        : response.createException().flatMap(Mono::error))
                .timeout(timeout)
                .doOnNext(fetched -> {
                    lastSuccess = fetched;
                    failedBefore = false;
                })
                .doOnError(ex -> {
                    lastFailureAt = nanoClock.getAsLong();
                    failedBefore = true;
                })
                .doFinally(signal -> clearInFlight())
                .cache();
        inFlight = fetch;
        return fetch;
    }

    private synchronized void clearInFlight() {
        inFlight = null;
    }

    private record Fetched(String body, MediaType contentType, long fetchedAt) {

        ClientResponse toResponse() {
            return ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, contentType.toString())
                    .body(body)
                    .build();
        }
    }
}
