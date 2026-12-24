package com.chaos.web.reactive.idempotent;

import java.util.function.Function;
import org.springframework.web.method.HandlerMethod;
import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.idempotent.IdempotentRecord;
import com.chaos.core.idempotent.IdempotentRecordStore;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import com.chaos.core.idempotent.IdempotentAcquisition;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 响应式请求幂等校验过滤器。
 *
 * <p>配置的变更方法（默认 POST/PUT/PATCH/DELETE）携带 {@code Idempotency-Key}（或自定义头名）时，
 * 先原子占位再执行业务；命中重复提交返回 {@code 409} 统一 {@code ApiResult} JSON。</p>
 *
 * <p>关键语义（与 Servlet 栈 {@code IdempotentInterceptor} 对齐）：</p>
 * <ul>
 *     <li><strong>失败释放：</strong>下游抛出异常，或响应状态码 {@code >= 400}（异常已被全局异常处理器转换为错误响应）时
 *     释放占位，客户端可以用同一个 key 重试；只有成功响应才在 TTL 内阻止重复提交。请求在业务确认成功前被取消
 *     （客户端断开、超时）同样释放占位。</li>
 *     <li><strong>作用域隔离：</strong>占位键包含租户、用户、方法与路径，不同用户使用相同 key 不会互相阻塞。
 *     租户与用户取自 {@code ReactiveTraceWebFilter} 建立的可信上下文。</li>
 *     <li><strong>响应回放：</strong>开启 {@code chaos.web.idempotent.replay.enabled} 后，成功响应保存为快照，
 *     重复请求直接返回首次的状态码、响应体与指定响应头；流式或超限响应不保存，重复请求仍返回 409。</li>
 *     <li><strong>输入校验：</strong>key 必须是 1~128 位可打印 ASCII，非法 key 返回 {@code 400}，不会直接写入存储。</li>
 *     <li><strong>载荷指纹：</strong>开启 {@code chaos.web.idempotent.include-payload-digest} 后，
 *     查询串、表单与请求体前缀（最多 64 KiB）的 SHA-256 作为指纹随占位原子写入；同一个 key 携带不同载荷再次提交返回
 *     {@code 422}（{@code COMMON_IDEMPOTENT_PAYLOAD_MISMATCH}），相同载荷仍返回 {@code 409} 或回放。
 *     另以 {@code <key>:fp=<sha256>} 标记保存指纹，供占位过期后的快照回放校验。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveIdempotentWebFilter implements WebFilter, Ordered {

    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

    /**
     * 幂等 key 的最大长度（字符数）。
     */
    static final int MAX_KEY_LENGTH = 128;

    /**
     * 同名多值响应头的拼接分隔符，与 Servlet 栈快照格式一致。
     */
    private static final String MULTI_HEADER_DELIMITER = "\n";

    /**
     * 指纹标记 key 的分隔段：{@code <占位 key>:fp=<sha256>}，与 Servlet 栈一致。
     */
    static final String FINGERPRINT_SEGMENT = ":fp=";

    /**
     * 指纹标记比占位多保留的时长，保证在占位与响应快照有效期内指纹始终可查。
     */
    private static final Duration FINGERPRINT_TTL_MARGIN = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(ReactiveIdempotentWebFilter.class);

    private final ChaosWebReactiveProperties properties;
    private final ReactiveIdempotentRepository repository;
    private final ChaosMetrics metrics;
    private final MessageSource messageSource;
    private final IdempotentRecordStore recordStore;

    private volatile Function<ServerWebExchange, Mono<HandlerMethod>> handlerMethodResolver;

    /**
     * 创建响应式幂等过滤器。
     */
    public ReactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ChaosMetrics metrics) {
        this(properties, repository, metrics, null);
    }

    /**
     * 创建支持应用 {@link MessageSource} 国际化的响应式幂等过滤器。
     */
    public ReactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ChaosMetrics metrics,
            MessageSource messageSource) {
        this(properties, repository, metrics, messageSource, null);
    }

    /**
     * 创建支持响应回放的响应式幂等过滤器。
     *
     * @param properties 响应式 Web 配置
     * @param repository 幂等占位仓储
     * @param metrics 治理指标端口，可为 {@code null}
     * @param messageSource 应用消息源，可为 {@code null}
     * @param recordStore 响应快照存储，为 {@code null} 时不回放；阻塞调用在弹性线程池执行
     */
    public ReactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ChaosMetrics metrics,
            MessageSource messageSource,
            IdempotentRecordStore recordStore) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.messageSource = messageSource;
        this.recordStore = recordStore;
        warnIfFingerprintNotAtomic(repository, properties);
    }

    /**
     * 开启载荷指纹但仓储没有覆盖带指纹的原子占位方法时提示：占位与指纹标记分两步写入，
     * 并发重复请求落在两步之间会被误判为 422（应为 409）。
     */
    private static void warnIfFingerprintNotAtomic(
            ReactiveIdempotentRepository repository, ChaosWebReactiveProperties properties) {
        if (!properties.getIdempotent().isIncludePayloadDigest()) {
            return;
        }
        try {
            Class<?> declaring = repository.getClass()
                    .getMethod("acquire", String.class, Duration.class, String.class)
                    .getDeclaringClass();
            if (declaring == ReactiveIdempotentRepository.class) {
                log.warn("幂等仓储 {} 没有覆盖 acquire(key, ttl, fingerprint)，载荷指纹按非原子方式校验："
                        + "并发重复请求可能被误判为 422；请实现原子占位与指纹比较", repository.getClass().getName());
            }
        } catch (NoSuchMethodException ex) {
            // 接口方法一定存在，不会走到这里
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ChaosWebReactiveProperties.Idempotent config = properties.getIdempotent();
        if (!config.isEnabled()) {
            return chain.filter(exchange);
        }
        Function<ServerWebExchange, Mono<HandlerMethod>> resolver = handlerMethodResolver;
        if (resolver == null) {
            return filter(exchange, chain, config, null);
        }
        return resolver.apply(exchange)
                .onErrorResume(ex -> Mono.empty())
                .map(handlerMethod -> Optional.ofNullable(handlerMethod.getMethodAnnotation(Idempotent.class)))
                .defaultIfEmpty(Optional.empty())
                .flatMap(annotation -> filter(exchange, chain, config, annotation.orElse(null)));
    }

    /**
     * 设置控制器方法解析器，使 {@link Idempotent} 注解在运行时生效。
     *
     * <p>未设置时过滤器只认请求头：客户端不带 {@code Idempotency-Key} 就完全跳过，
     * {@code @Idempotent(requireKey = true)} 只出现在接口文档里。设置后，标注了 {@link Idempotent} 的方法：
     * 固定 {@code key} 直接作为幂等 key；否则缺少请求头且 {@code requireKey = true} 时返回 400；
     * 并且不再受 {@code chaos.web.idempotent.methods} 限制。</p>
     *
     * @param handlerMethodResolver 控制器方法解析器，可为 {@code null}
     * @since 4.4.0
     */
    public void setHandlerMethodResolver(Function<ServerWebExchange, Mono<HandlerMethod>> handlerMethodResolver) {
        this.handlerMethodResolver = handlerMethodResolver;
    }

    private Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain,
            ChaosWebReactiveProperties.Idempotent config, Idempotent annotation) {
        HttpMethod method = exchange.getRequest().getMethod();
        if (method == null) {
            return chain.filter(exchange);
        }
        // 未标注的方法保持原有约定：只对配置的 HTTP 方法、且客户端带了请求头时生效。
        if (annotation == null
                && config.getMethods().stream().noneMatch(m -> m.equalsIgnoreCase(method.name()))) {
            return chain.filter(exchange);
        }
        String key = annotation != null && !annotation.key().isBlank()
                ? annotation.key()
                : exchange.getRequest().getHeaders().getFirst(config.getHeaderName());
        if (key == null || key.isBlank()) {
            if (annotation != null && annotation.requireKey()) {
                metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web-reactive");
                return ReactiveErrorResponseWriter.write(
                        exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST, messageSource);
            }
            return chain.filter(exchange);
        }
        key = key.trim();
        if (!isValidKey(key)) {
            return ReactiveErrorResponseWriter.write(
                    exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST, messageSource);
        }
        String scopedKey = scopedKey(exchange, method, key);
        if (!config.isIncludePayloadDigest()) {
            return proceed(exchange, chain, scopedKey, null);
        }
        return ReactivePayloadFingerprinter.fingerprint(exchange, config.maxPayloadDigestBytes(),
                (fingerprinted, fingerprint) -> proceed(fingerprinted, chain, scopedKey, fingerprint),
                this::rejectPayloadTooLarge);
    }

    /**
     * 请求体超过摘要上限时返回 413：只对前缀求摘要会把后半段不同的载荷误判为同一请求。
     */
    private Mono<Void> rejectPayloadTooLarge(ServerWebExchange exchange) {
        metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web-reactive");
        HttpStatus status = HttpStatus.CONTENT_TOO_LARGE;
        return ReactiveErrorResponseWriter.write(exchange, status,
                com.chaos.core.exception.ErrorCodeConventions.forHttpStatus(
                        status.value(), status.name(), status.getReasonPhrase()),
                messageSource);
    }

    /**
     * 查快照（开启回放时）后抢占位执行；{@code fingerprint} 为空表示未开启载荷指纹。
     */
    private Mono<Void> proceed(
            ServerWebExchange exchange, WebFilterChain chain, String scopedKey, String fingerprint) {
        ChaosWebReactiveProperties.Idempotent config = properties.getIdempotent();
        if (recordStore == null || !config.getReplay().isEnabled()) {
            return execute(exchange, chain, scopedKey, fingerprint, null);
        }
        // 先查快照再抢占位：占位先过期而快照仍在时，不能重新执行业务
        return Mono.fromCallable(() -> recordStore.find(scopedKey))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(ex -> {
                    log.warn("Failed to read idempotent response record, falling back to normal execution, key={}",
                            scopedKey, ex);
                    return Mono.just(Optional.empty());
                })
                .flatMap(record -> {
                    if (record.isPresent()) {
                        return replayIfPayloadMatches(exchange, scopedKey, fingerprint, record.get());
                    }
                    BodyCapturingResponse response = new BodyCapturingResponse(
                            exchange.getResponse(), config.getReplay().getMaxBodySize().toBytes());
                    return execute(exchange.mutate().response(response).build(), chain, scopedKey, fingerprint,
                            response);
                });
    }

    /**
     * 已有快照时：开启指纹且指纹标记不存在（载荷不同）返回 422，否则回放。
     */
    private Mono<Void> replayIfPayloadMatches(
            ServerWebExchange exchange, String scopedKey, String fingerprint, IdempotentRecord record) {
        Mono<Boolean> matches = fingerprint == null
                ? Mono.just(Boolean.TRUE)
                : repository.exists(scopedKey + FINGERPRINT_SEGMENT + fingerprint);
        return matches
                .map(Boolean.TRUE::equals)
                .onErrorResume(ex -> {
                    log.warn("Reactive idempotent repository error for key={}: {}", scopedKey, ex.getMessage());
                    return Mono.empty();
                })
                .flatMap(matched -> {
                    if (!matched) {
                        return rejectPayloadMismatch(exchange).thenReturn(Boolean.TRUE);
                    }
                    metrics.increment(ChaosMeterNames.IDEMPOTENT_REPLAYED, ChaosMeterNames.TAG_SOURCE, "web-reactive");
                    return replay(exchange, record).thenReturn(Boolean.TRUE);
                })
                .switchIfEmpty(Mono.defer(() -> ReactiveErrorResponseWriter.write(exchange,
                        HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE, messageSource)
                        .thenReturn(Boolean.TRUE)))
                .then();
    }

    private Mono<Void> rejectPayloadMismatch(ServerWebExchange exchange) {
        metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED, ChaosMeterNames.TAG_SOURCE, "web-reactive");
        return ReactiveErrorResponseWriter.write(exchange, HttpStatus.UNPROCESSABLE_CONTENT,
                CommonErrorCode.IDEMPOTENT_PAYLOAD_MISMATCH, messageSource);
    }

    /**
     * 抢占位：开启指纹时占位与指纹比较在仓储内原子完成；仓储不支持时回退到指纹标记校验。
     */
    private Mono<Acquisition> acquire(String scopedKey, String fingerprint) {
        Duration ttl = properties.getIdempotent().getTtl();
        if (fingerprint == null) {
            return repository.acquire(scopedKey, ttl)
                    .map(Acquisition::acquired)
                    .defaultIfEmpty(Acquisition.DUPLICATE);
        }
        return repository.acquire(scopedKey, ttl, fingerprint)
                .defaultIfEmpty(IdempotentAcquisition.duplicate())
                .flatMap(result -> switch (result.outcome()) {
                    case ACQUIRED -> Mono.just(Acquisition.acquired(result.ownerToken()));
                    case PAYLOAD_MISMATCH -> Mono.just(Acquisition.MISMATCH);
                    case UNVERIFIED -> repository.exists(scopedKey + FINGERPRINT_SEGMENT + fingerprint)
                            .map(exists -> Boolean.TRUE.equals(exists) ? Acquisition.DUPLICATE : Acquisition.MISMATCH);
                    case DUPLICATE -> Mono.just(Acquisition.DUPLICATE);
                });
    }

    /**
     * 抢占后执行业务；{@code capture} 不为空时在成功后保存响应快照。
     */
    private Mono<Void> execute(ServerWebExchange exchange, WebFilterChain chain, String scopedKey,
            String fingerprint, BodyCapturingResponse capture) {
        String fingerprintKey = fingerprint == null ? null : scopedKey + FINGERPRINT_SEGMENT + fingerprint;
        Duration fingerprintTtl = properties.getIdempotent().getTtl().plus(FINGERPRINT_TTL_MARGIN);
        return acquire(scopedKey, fingerprint)
                .onErrorResume(ex -> {
                    log.warn("Reactive idempotent repository error for key={}: {}", scopedKey, ex.getMessage());
                    return Mono.just(Acquisition.FAILED);
                })
                .flatMap(acquisition -> {
                    if (acquisition.state() == State.FAILED) {
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.SERVICE_UNAVAILABLE, CommonErrorCode.SERVICE_UNAVAILABLE, messageSource);
                    }
                    if (acquisition.state() == State.DUPLICATE) {
                        metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED,
                                ChaosMeterNames.TAG_SOURCE, "web-reactive");
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.CONFLICT, CommonErrorCode.IDEMPOTENT_REJECTED, messageSource);
                    }
                    if (acquisition.state() == State.MISMATCH) {
                        return rejectPayloadMismatch(exchange);
                    }
                    String ownerToken = acquisition.ownerToken();
                    // succeeded：业务已成功、占位应保留；released：释放已完成，取消时无需重复释放
                    AtomicBoolean succeeded = new AtomicBoolean();
                    AtomicBoolean released = new AtomicBoolean();
                    // 占位本身已携带指纹（并发重复请求据此判定）；独立指纹标记只服务于占位过期后的快照回放校验
                    Mono<Void> markFingerprint = fingerprintKey == null
                            ? Mono.empty()
                            : repository.save(fingerprintKey, fingerprintTtl);
                    return markFingerprint
                            .then(chain.filter(exchange))
                            .then(Mono.defer(() -> {
                                if (failed(exchange)) {
                                    return release(scopedKey, ownerToken, fingerprintKey, released);
                                }
                                succeeded.set(true);
                                return refreshFingerprint(fingerprintKey, fingerprintTtl)
                                        .then(saveRecord(scopedKey, capture));
                            }))
                            .onErrorResume(ex -> release(scopedKey, ownerToken, fingerprintKey, released)
                                    .onErrorResume(removeError -> {
                                        ex.addSuppressed(removeError);
                                        return Mono.empty();
                                    })
                                    .then(Mono.error(ex)))
                            .doOnCancel(() -> releaseOnCancel(scopedKey, ownerToken, fingerprintKey, succeeded,
                                    released));
                });
    }

    private Mono<Void> release(String scopedKey, String ownerToken, String fingerprintKey, AtomicBoolean released) {
        Mono<Void> removeFingerprint = fingerprintKey == null ? Mono.empty() : repository.remove(fingerprintKey);
        return repository.release(scopedKey, ownerToken)
                .then(removeFingerprint)
                .doOnSuccess(ignored -> released.set(true));
    }

    /**
     * 成功后刷新指纹标记有效期，使其覆盖随后写入的响应快照；失败只影响后续回放校验，不影响本次响应。
     */
    private Mono<Void> refreshFingerprint(String fingerprintKey, Duration fingerprintTtl) {
        if (fingerprintKey == null) {
            return Mono.empty();
        }
        return repository.save(fingerprintKey, fingerprintTtl)
                .onErrorResume(ex -> {
                    log.warn("Failed to refresh idempotent payload fingerprint, key={}", fingerprintKey, ex);
                    return Mono.empty();
                });
    }

    /**
     * 客户端断开等取消信号不会触发完成或错误回调；业务未确认成功时必须另起订阅释放占位，否则 key 在 TTL 内一直被锁住。
     * 释放以持有者令牌比对删除，与正常路径重复执行也不会误删他人占位。
     */
    private void releaseOnCancel(String scopedKey, String ownerToken, String fingerprintKey,
            AtomicBoolean succeeded, AtomicBoolean released) {
        if (succeeded.get() || released.get()) {
            return;
        }
        release(scopedKey, ownerToken, fingerprintKey, released)
                .subscribe(null, ex -> log.warn("Failed to release idempotent key after cancellation, key={}",
                        scopedKey, ex));
    }

    private Mono<Void> saveRecord(String key, BodyCapturingResponse response) {
        if (response == null) {
            return Mono.empty();
        }
        if (response.isStreaming() || response.isOverflowed()) {
            metrics.increment(ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED,
                    ChaosMeterNames.TAG_REASON, response.isStreaming() ? "streaming" : "too-large");
            return Mono.empty();
        }
        HttpHeaders headers = response.getHeaders();
        Map<String, String> stored = new LinkedHashMap<>();
        for (String name : properties.getIdempotent().getReplay().getStoredHeaders()) {
            List<String> values = name == null || name.isBlank() ? null : headers.get(name);
            if (values != null && !values.isEmpty()) {
                stored.put(name, String.join(MULTI_HEADER_DELIMITER, values));
            }
        }
        HttpStatusCode status = response.getStatusCode();
        IdempotentRecord record = new IdempotentRecord(
                status == null ? HttpStatus.OK.value() : status.value(),
                headers.getFirst(HttpHeaders.CONTENT_TYPE),
                response.capturedBody(),
                stored,
                System.currentTimeMillis());
        return Mono.<Void>fromRunnable(() -> recordStore.save(key, record, properties.getIdempotent().getTtl()))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(ex -> {
                    // 业务已经成功，快照写入失败只影响后续能否回放
                    log.warn("Failed to save idempotent response record, key={}", key, ex);
                    metrics.increment(ChaosMeterNames.IDEMPOTENT_RECORD_SKIPPED, ChaosMeterNames.TAG_REASON, "error");
                    return Mono.empty();
                });
    }

    private static Mono<Void> replay(ServerWebExchange exchange, IdempotentRecord record) {
        ServerHttpResponse response = exchange.getResponse();
        response.setRawStatusCode(record.statusCode());
        HttpHeaders headers = response.getHeaders();
        if (record.contentType() != null) {
            headers.set(HttpHeaders.CONTENT_TYPE, record.contentType());
        }
        record.headers().forEach((name, value) -> {
            if (!ChaosHeaders.TRACE_ID.equalsIgnoreCase(name)) {
                headers.put(name, new ArrayList<>(List.of(value.split(MULTI_HEADER_DELIMITER, -1))));
            }
        });
        headers.set(ChaosHeaders.IDEMPOTENCY_REPLAYED, "true");
        byte[] body = record.body();
        headers.setContentLength(body.length);
        return body.length == 0
                ? response.setComplete()
                : response.writeWith(Mono.fromSupplier(() -> response.bufferFactory().wrap(body)));
    }

    /**
     * 判断业务是否失败：全局异常处理器会把异常转换为正常完成的错误响应，因此只看异常不够，还要看状态码。
     */
    private static boolean failed(ServerWebExchange exchange) {
        HttpStatusCode status = exchange.getResponse().getStatusCode();
        return status != null && status.value() >= 400;
    }

    /**
     * 组装隔离后的占位键：{@code tenant:user:METHOD:path:key}。匿名请求的租户与用户为空字符串。
     */
    private static String scopedKey(ServerWebExchange exchange, HttpMethod method, String key) {
        RequestContextSnapshot context = ReactiveRequestContext.fromExchange(exchange);
        String tenant = context == null || context.tenantId() == null ? "" : context.tenantId();
        String user = context == null || context.userId() == null ? "" : context.userId();
        return tenant + ":" + user + ":" + method.name() + ":" + exchange.getRequest().getPath().value() + ":" + key;
    }

    /**
     * key 只允许 1~128 位可打印 ASCII（0x21~0x7E），避免超长或控制字符进入存储与日志。
     */
    static boolean isValidKey(String key) {
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            return false;
        }
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < 0x21 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    /**
     * 占位结果：成功时携带持有者令牌，重复请求与存储故障只有状态。
     */
    private record Acquisition(State state, String ownerToken) {

        private static final Acquisition DUPLICATE = new Acquisition(State.DUPLICATE, null);

        private static final Acquisition FAILED = new Acquisition(State.FAILED, null);

        private static final Acquisition MISMATCH = new Acquisition(State.MISMATCH, null);

        private static Acquisition acquired(String ownerToken) {
            return new Acquisition(State.ACQUIRED, ownerToken);
        }
    }

    private enum State {
        ACQUIRED,
        DUPLICATE,
        MISMATCH,
        FAILED
    }
}
