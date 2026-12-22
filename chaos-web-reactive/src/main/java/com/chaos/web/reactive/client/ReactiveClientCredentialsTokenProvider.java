package com.chaos.web.reactive.client;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * 以 OAuth2 {@code client_credentials} 申请并缓存服务令牌的非阻塞实现。
 *
 * <p>并发请求共享同一次申请；令牌在到期前 30 秒或被下游拒绝后重新申请，申请失败不缓存。
 * 凭据只发往构造时固定的授权服务地址。</p>
 *
 * <p>申请失败后按 1 秒起、上限 30 秒的指数退避：退避期内直接失败，不再访问授权服务（与 Servlet 端
 * {@code ClientCredentialsTokenProvider} 一致），避免授权服务故障时每次出站调用都等待一次申请超时。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveClientCredentialsTokenProvider implements ReactiveServiceTokenProvider {

    private static final Duration REFRESH_AHEAD = Duration.ofSeconds(30);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private static final ParameterizedTypeReference<Map<String, Object>> TOKEN_RESPONSE =
            new ParameterizedTypeReference<>() {
            };

    private final Clock clock;

    private final Mono<CachedToken> cached;

    private volatile String rejectedToken;

    static final long INITIAL_BACKOFF_MILLIS = 1_000L;

    static final long MAX_BACKOFF_MILLIS = 30_000L;

    private volatile Instant retryAt;

    private volatile int failures;

    /**
     * 创建服务令牌提供方。
     *
     * @param webClient 访问授权服务的客户端，不应挂载本提供方对应的令牌过滤器
     * @param tokenUri 令牌端点完整地址
     * @param clientId 服务客户端标识
     * @param clientSecret 服务密钥，不得记录日志
     * @param scope 申请的 scope，为空时由授权服务决定
     * @param clock 时钟
     */
    public ReactiveClientCredentialsTokenProvider(
            WebClient webClient, String tokenUri, String clientId, String clientSecret, String scope, Clock clock) {
        Objects.requireNonNull(webClient, "webClient must not be null");
        if (isBlank(tokenUri) || isBlank(clientId) || isBlank(clientSecret)) {
            throw new IllegalArgumentException("tokenUri, clientId and clientSecret must not be blank");
        }
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        if (!isBlank(scope)) {
            form.add("scope", scope.trim());
        }
        this.cached = webClient.post()
                .uri(tokenUri)
                .headers(headers -> headers.setBasicAuth(formEncode(clientId), formEncode(clientSecret)))
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData(form))
                .retrieve()
                .bodyToMono(TOKEN_RESPONSE)
                .timeout(REQUEST_TIMEOUT)
                .map(this::toCachedToken)
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("授权服务未返回有效服务令牌")))
                .doOnNext(token -> {
                    failures = 0;
                    retryAt = null;
                })
                .doOnError(this::recordFailure)
                .cacheInvalidateIf(this::isStale);
    }

    /** RFC 6749 §2.3.1：client_id 与 client_secret 先做 form-urlencoded 编码再组装 Basic 头，授权服务器会对应解码。 */
    private static String formEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Override
    public Mono<String> token() {
        return Mono.defer(() -> {
            Instant until = retryAt;
            if (until != null && clock.instant().isBefore(until)) {
                return Mono.error(new IllegalStateException(
                        "服务令牌申请最近失败，退避至 " + until + " 后重试"));
            }
            return cached.map(CachedToken::value);
        });
    }

    private void recordFailure(Throwable ex) {
        int attempts = Math.min(failures + 1, 31);
        failures = attempts;
        long backoff = Math.min(MAX_BACKOFF_MILLIS, INITIAL_BACKOFF_MILLIS << Math.min(attempts - 1, 16));
        retryAt = clock.instant().plusMillis(backoff);
    }

    @Override
    public void invalidate(String token) {
        this.rejectedToken = token;
    }

    private boolean isStale(CachedToken token) {
        return !clock.instant().isBefore(token.refreshAt()) || token.value().equals(rejectedToken);
    }

    private CachedToken toCachedToken(Map<String, Object> response) {
        if (!(response.get("access_token") instanceof String value) || value.isBlank()
                || !(response.get("expires_in") instanceof Number expiresIn) || expiresIn.longValue() <= 0) {
            throw new IllegalStateException("授权服务未返回有效服务令牌");
        }
        long seconds = Math.max(1L, expiresIn.longValue() - REFRESH_AHEAD.toSeconds());
        return new CachedToken(value, clock.instant().plusSeconds(seconds));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record CachedToken(String value, Instant refreshAt) {
    }
}
