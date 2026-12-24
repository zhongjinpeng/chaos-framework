package com.chaos.web.reactive.security;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.security.api.auth.LoginUser;
import com.chaos.security.api.signature.ApiCredential;
import com.chaos.security.api.signature.ApiSignatureErrorCode;
import com.chaos.security.api.signature.ApiSignatureVerifier;
import com.chaos.security.api.signature.ApiSignatures;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 开放 API 签名校验过滤器，签名算法、错误码与防重放规则与 Servlet 的 {@code ApiSignatureFilter} 一致。
 *
 * <p>命中配置路径的请求以签名代替 Bearer 认证，通过后当前用户为 {@code app:<appKey>}；失败返回 401。
 * 凭据与 nonce 查询可能访问 Redis，在弹性线程池执行，异常时返回 503，不放行。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveApiSignatureWebFilter implements WebFilter, Ordered {

    /**
     * 位于限流（{@code +10}）之后、Bearer 认证（{@code +12}）之前。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 11;

    /**
     * 调用方的用户 ID 前缀。
     */
    public static final String APP_USER_PREFIX = "app:";

    private static final Logger log = LoggerFactory.getLogger(ReactiveApiSignatureWebFilter.class);

    private final ApiSignatureVerifier verifier;

    private final List<PathPattern> paths;

    private final int maxBodyBytes;

    private final ChaosMetrics metrics;

    private final MessageSource messageSource;

    /**
     * 创建签名校验过滤器。
     *
     * @param verifier 签名校验器
     * @param paths 需要签名的路径
     * @param maxBodyBytes 请求体最大字节数
     * @param metrics 治理指标端口，可为 {@code null}
     * @param messageSource 应用消息源，可为 {@code null}
     */
    public ReactiveApiSignatureWebFilter(
            ApiSignatureVerifier verifier,
            List<String> paths,
            long maxBodyBytes,
            ChaosMetrics metrics,
            MessageSource messageSource) {
        this.verifier = Objects.requireNonNull(verifier, "verifier must not be null");
        this.paths = paths.stream().map(PathPatternParser.defaultInstance::parse).toList();
        this.maxBodyBytes = (int) Math.min(maxBodyBytes, Integer.MAX_VALUE - 8);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.messageSource = messageSource;
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (paths.stream().noneMatch(pattern -> pattern.matches(request.getPath().pathWithinApplication()))) {
            return chain.filter(exchange);
        }
        HttpHeaders headers = request.getHeaders();
        // 先检查签名头齐全，避免匿名请求驱动请求体读取与摘要计算
        if (isBlank(headers.getFirst(ChaosHeaders.APP_KEY)) || isBlank(headers.getFirst(ChaosHeaders.TIMESTAMP))
                || isBlank(headers.getFirst(ChaosHeaders.NONCE)) || isBlank(headers.getFirst(ChaosHeaders.SIGNATURE))) {
            return reject(exchange, ApiSignatureErrorCode.API_SIGNATURE_MISSING_UNAUTHORIZED);
        }
        if (headers.getContentLength() > maxBodyBytes) {
            return reject(exchange, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
        }
        return DataBufferUtils.join(request.getBody(), maxBodyBytes)
                .map(ReactiveApiSignatureWebFilter::toBytes)
                .defaultIfEmpty(new byte[0])
                .map(Optional::of)
                .onErrorResume(DataBufferLimitException.class, ex -> Mono.just(Optional.empty()))
                .flatMap(body -> body.isEmpty()
                        ? reject(exchange, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED)
                        : verify(exchange, chain, body.get()));
    }

    private Mono<Void> verify(ServerWebExchange exchange, WebFilterChain chain, byte[] body) {
        ServerHttpRequest request = exchange.getRequest();
        HttpHeaders headers = request.getHeaders();
        if (!ApiSignatures.isWellFormedQuery(request.getURI().getRawQuery())) {
            // 畸形查询串（如 ?a=%zz）是请求无效，不是校验服务故障：返回 401，不打错误堆栈。
            return reject(exchange, ApiSignatureErrorCode.API_SIGNATURE_INVALID_UNAUTHORIZED);
        }
        return Mono.fromCallable(() -> Optional.of(verifier.verify(new ApiSignatureVerifier.SignedRequest(
                        request.getMethod().name(),
                        request.getPath().pathWithinApplication().value(),
                        request.getURI().getRawQuery(),
                        headers.getFirst(ChaosHeaders.APP_KEY),
                        headers.getFirst(ChaosHeaders.TIMESTAMP),
                        headers.getFirst(ChaosHeaders.NONCE),
                        headers.getFirst(ChaosHeaders.SIGNATURE),
                        ApiSignatures.sha256Hex(body)))))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(ex -> {
                    log.error("API signature verification unavailable, rejecting request", ex);
                    return Mono.just(Optional.empty());
                })
                .flatMap(result -> {
                    if (result.isEmpty()) {
                        return ReactiveErrorResponseWriter.write(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                CommonErrorCode.SERVICE_UNAVAILABLE, messageSource);
                    }
                    return result.get().passed()
                            ? proceed(exchange, chain, result.get().credential(), body)
                            : reject(exchange, result.get().errorCode());
                });
    }

    private static Mono<Void> proceed(
            ServerWebExchange exchange, WebFilterChain chain, ApiCredential credential, byte[] body) {
        RequestContextSnapshot base = ReactiveRequestContext.fromExchange(exchange);
        RequestContextSnapshot updated = (base == null ? RequestContextSnapshot.empty() : base)
                .withUserId(APP_USER_PREFIX + credential.appKey())
                .withTenantId(credential.tenantId());
        LoginUser user = new LoginUser(updated.userId(), credential.appKey(), updated.tenantId(),
                Set.of("api-client"), credential.permissions());
        ServerHttpRequest replayable = new ServerHttpRequestDecorator(exchange.getRequest()) {
            @Override
            public Flux<DataBuffer> getBody() {
                return body.length == 0
                        ? Flux.empty()
                        : Flux.defer(() -> Flux.just(exchange.getResponse().bufferFactory().wrap(body)));
            }
        };
        return ReactiveBearerAuthenticationWebFilter.continueAuthenticated(
                exchange.mutate().request(replayable).build(), chain, user, updated, null);
    }

    private Mono<Void> reject(ServerWebExchange exchange, ApiSignatureErrorCode errorCode) {
        metrics.increment(
                ChaosMeterNames.SECURITY_AUTH_FAILED,
                ChaosMeterNames.TAG_SOURCE, "resource-server",
                ChaosMeterNames.TAG_REASON, "invalid-signature");
        return ReactiveErrorResponseWriter.write(exchange, HttpStatus.UNAUTHORIZED, errorCode, messageSource);
    }

    private static byte[] toBytes(DataBuffer buffer) {
        try {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(buffer);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
