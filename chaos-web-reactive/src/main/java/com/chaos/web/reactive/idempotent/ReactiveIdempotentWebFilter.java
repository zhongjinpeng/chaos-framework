package com.chaos.web.reactive.idempotent;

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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
 *     释放占位，客户端可以用同一个 key 重试；只有成功响应才在 TTL 内阻止重复提交。</li>
 *     <li><strong>作用域隔离：</strong>占位键包含租户、用户、方法与路径，不同用户使用相同 key 不会互相阻塞。
 *     租户与用户取自 {@code ReactiveTraceWebFilter} 建立的可信上下文。</li>
 *     <li><strong>响应回放：</strong>开启 {@code chaos.web.reactive.idempotent.replay.enabled} 后，成功响应保存为快照，
 *     重复请求直接返回首次的状态码、响应体与指定响应头；流式或超限响应不保存，重复请求仍返回 409。</li>
 *     <li><strong>输入校验：</strong>key 必须是 1~128 位可打印 ASCII，非法 key 返回 {@code 400}，不会直接写入存储。</li>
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

    private static final Logger log = LoggerFactory.getLogger(ReactiveIdempotentWebFilter.class);

    private final ChaosWebReactiveProperties properties;
    private final ReactiveIdempotentRepository repository;
    private final ChaosMetrics metrics;
    private final MessageSource messageSource;
    private final IdempotentRecordStore recordStore;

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
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ChaosWebReactiveProperties.Idempotent config = properties.getIdempotent();
        if (!config.isEnabled()) {
            return chain.filter(exchange);
        }
        HttpMethod method = exchange.getRequest().getMethod();
        if (method == null || config.getMethods().stream().noneMatch(m -> m.equalsIgnoreCase(method.name()))) {
            return chain.filter(exchange);
        }
        String key = exchange.getRequest().getHeaders().getFirst(config.getHeaderName());
        if (key == null || key.isBlank()) {
            return chain.filter(exchange);
        }
        key = key.trim();
        if (!isValidKey(key)) {
            return ReactiveErrorResponseWriter.write(
                    exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST, messageSource);
        }
        String scopedKey = scopedKey(exchange, method, key);
        if (recordStore == null || !config.getReplay().isEnabled()) {
            return execute(exchange, chain, scopedKey, null);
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
                        metrics.increment(ChaosMeterNames.IDEMPOTENT_REPLAYED,
                                ChaosMeterNames.TAG_SOURCE, "web-reactive");
                        return replay(exchange, record.get());
                    }
                    BodyCapturingResponse response = new BodyCapturingResponse(
                            exchange.getResponse(), config.getReplay().getMaxBodySize().toBytes());
                    return execute(exchange.mutate().response(response).build(), chain, scopedKey, response);
                });
    }

    /**
     * 抢占后执行业务；{@code capture} 不为空时在成功后保存响应快照。
     */
    private Mono<Void> execute(
            ServerWebExchange exchange, WebFilterChain chain, String scopedKey, BodyCapturingResponse capture) {
        return repository.acquire(scopedKey, properties.getIdempotent().getTtl())
                .map(Acquisition::acquired)
                .defaultIfEmpty(Acquisition.DUPLICATE)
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
                    String ownerToken = acquisition.ownerToken();
                    return chain.filter(exchange)
                            .then(Mono.defer(() -> failed(exchange)
                                    ? repository.release(scopedKey, ownerToken)
                                    : saveRecord(scopedKey, capture)))
                            .onErrorResume(ex -> repository.release(scopedKey, ownerToken)
                                    .onErrorResume(removeError -> {
                                        ex.addSuppressed(removeError);
                                        return Mono.empty();
                                    })
                                    .then(Mono.error(ex)));
                });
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

        private static Acquisition acquired(String ownerToken) {
            return new Acquisition(State.ACQUIRED, ownerToken);
        }
    }

    private enum State {
        ACQUIRED,
        DUPLICATE,
        FAILED
    }
}
