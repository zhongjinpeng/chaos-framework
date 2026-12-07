package com.chaos.web.reactive.idempotent;

import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.web.reactive.config.ChaosWebReactiveProperties;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.web.reactive.filter.ReactiveErrorResponseWriter;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import java.util.Objects;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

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

    private final ChaosWebReactiveProperties properties;
    private final ReactiveIdempotentRepository repository;
    private final ChaosMetrics metrics;

    /**
     * 创建响应式幂等过滤器。
     */
    public ReactiveIdempotentWebFilter(
            ChaosWebReactiveProperties properties,
            ReactiveIdempotentRepository repository,
            ChaosMetrics metrics) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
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
            return ReactiveErrorResponseWriter.write(exchange, HttpStatus.BAD_REQUEST, CommonErrorCode.BAD_REQUEST);
        }
        String scopedKey = scopedKey(exchange, method, key);
        return repository.saveIfAbsent(scopedKey, config.getTtl())
                .flatMap(acquired -> {
                    if (!Boolean.TRUE.equals(acquired)) {
                        metrics.increment(ChaosMeterNames.IDEMPOTENT_REJECTED,
                                ChaosMeterNames.TAG_SOURCE, "web-reactive");
                        return ReactiveErrorResponseWriter.write(
                                exchange, HttpStatus.CONFLICT, CommonErrorCode.IDEMPOTENT_REJECTED);
                    }
                    return chain.filter(exchange)
                            .then(Mono.defer(() -> failed(exchange) ? repository.remove(scopedKey) : Mono.<Void>empty()))
                            .onErrorResume(ex -> repository.remove(scopedKey)
                                    .onErrorResume(removeError -> {
                                        ex.addSuppressed(removeError);
                                        return Mono.empty();
                                    })
                                    .then(Mono.error(ex)));
                });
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
}
