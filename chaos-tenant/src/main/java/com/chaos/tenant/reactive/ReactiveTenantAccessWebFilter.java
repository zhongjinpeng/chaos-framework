package com.chaos.tenant.reactive;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.chaos.core.net.RequestPaths;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.exception.ErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.ApiResultJson;
import com.chaos.tenant.TenantAccessDecision;
import com.chaos.tenant.TenantAccessValidator;
import com.chaos.tenant.TenantDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.ContextView;

/**
 * WebFlux 响应式服务的租户状态校验过滤器。
 *
 * <p>在响应式追踪与认证过滤器之后执行，从 Reactor {@code Context} 或 {@link ServerWebExchange} 属性中读取
 * {@link RequestContextSnapshot} 的租户标识，在独立弹性线程池（默认 {@link Schedulers#boundedElastic()}）上调用
 * {@link TenantAccessValidator} 完成校验（避免 JDBC / Redis 阻塞 Netty EventLoop），校验通过后将 {@link TenantDescriptor}
 * 写入 Reactor {@code Context} 与请求属性；当底层租户状态查询异常时受控返回 HTTP 503 JSON。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveTenantAccessWebFilter implements WebFilter, Ordered {

    /**
     * 请求属性中保存已校验 {@link TenantDescriptor} 的键名。
     */
    public static final String TENANT_DESCRIPTOR_ATTRIBUTE =
            ReactiveTenantAccessWebFilter.class.getName() + ".tenantDescriptor";

    /**
     * 默认执行顺序：位于 {@code ReactiveTraceWebFilter} 与响应式认证过滤器之后、限流与幂等之前。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 15;

    private static final String REQUEST_CONTEXT_ATTRIBUTE = "com.chaos.web.reactive.requestContext";

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    private static final Logger LOGGER = LoggerFactory.getLogger(ReactiveTenantAccessWebFilter.class);

    private final TenantAccessValidator validator;

    private final List<String> excludePaths;

    private final ChaosMetrics metrics;

    private final Scheduler scheduler;

    /**
     * 创建响应式租户校验过滤器（默认使用 {@link Schedulers#boundedElastic()} 执行同步租户校验）。
     *
     * @param validator 租户访问校验器
     * @param excludePaths 免校验路径（Ant 风格）
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public ReactiveTenantAccessWebFilter(
            TenantAccessValidator validator, List<String> excludePaths, ChaosMetrics metrics) {
        this(validator, excludePaths, metrics, Schedulers.boundedElastic());
    }

    /**
     * 创建响应式租户校验过滤器并指定调度器。
     *
     * @param validator 租户访问校验器
     * @param excludePaths 免校验路径（Ant 风格）
     * @param metrics 治理指标端口，可为 {@code null}
     * @param scheduler 执行同步租户校验的调度器，为 {@code null} 时回退至 {@link Schedulers#boundedElastic()}
     */
    public ReactiveTenantAccessWebFilter(
            TenantAccessValidator validator,
            List<String> excludePaths,
            ChaosMetrics metrics,
            Scheduler scheduler) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.scheduler = scheduler == null ? Schedulers.boundedElastic() : scheduler;
    }

    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (shouldExclude(exchange)) {
            return chain.filter(exchange);
        }
        return Mono.deferContextual(ctx -> {
            RequestContextSnapshot snapshot = resolveSnapshot(ctx, exchange);
            String tenantId = snapshot == null ? "" : snapshot.tenantId();
            String traceId = snapshot == null ? "" : snapshot.traceId();
            return Mono.fromCallable(() -> validator.validate(tenantId))
                    .subscribeOn(scheduler)
                    .map(Optional::of)
                    .onErrorResume(ex -> {
                        LOGGER.error("Reactive tenant access validation failed for tenantId=" + tenantId, ex);
                        return Mono.just(Optional.empty());
                    })
                    .flatMap(optionalDecision -> {
                        if (optionalDecision.isEmpty()) {
                            return writeError(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                    CommonErrorCode.SERVICE_UNAVAILABLE,
                                    CommonErrorCode.SERVICE_UNAVAILABLE.message(), traceId);
                        }
                        TenantAccessDecision decision = optionalDecision.get();
                        if (!decision.allowed()) {
                            metrics.increment(ChaosMeterNames.TENANT_DENIED,
                                    ChaosMeterNames.TAG_SOURCE, "web-reactive",
                                    ChaosMeterNames.TAG_REASON, denialReason(decision));
                            if (decision.malformed()) {
                                return writeError(exchange, HttpStatus.BAD_REQUEST,
                                        CommonErrorCode.BAD_REQUEST, "tenant id is malformed", traceId);
                            }
                            if (decision.unavailable()) {
                                return writeError(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                        CommonErrorCode.SERVICE_UNAVAILABLE,
                                        CommonErrorCode.SERVICE_UNAVAILABLE.message(), traceId);
                            }
                            return writeError(exchange, HttpStatus.FORBIDDEN,
                                    CommonErrorCode.FORBIDDEN, "tenant access denied", traceId);
                        }
                        TenantDescriptor descriptor = decision.tenant();
                        if (!descriptor.tenantId().isBlank()) {
                            exchange.getAttributes().put(TENANT_DESCRIPTOR_ATTRIBUTE, descriptor);
                            return chain.filter(exchange)
                                    .contextWrite(context -> context.put(TenantDescriptor.class, descriptor));
                        }
                        return chain.filter(exchange);
                    });
        });
    }

    private boolean shouldExclude(ServerWebExchange exchange) {
        if (excludePaths.isEmpty()) {
            return false;
        }
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (RequestPaths.isAmbiguous(exchange.getRequest().getURI().getRawPath(), path)) {
            return false;
        }
        return excludePaths.stream().anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }

    private static String denialReason(TenantAccessDecision decision) {
        if (decision.malformed()) {
            return "malformed";
        }
        if (decision.unavailable()) {
            return "unavailable";
        }
        String tenantId = decision.tenant().tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return "missing";
        }
        return decision.tenant().status() == null
                ? "unknown"
                : decision.tenant().status().name().toLowerCase(Locale.ROOT);
    }

    static RequestContextSnapshot resolveSnapshot(ContextView context, ServerWebExchange exchange) {
        RequestContextSnapshot snapshot = context.getOrDefault(RequestContextSnapshot.class, null);
        if (snapshot != null) {
            return snapshot;
        }
        Object attribute = exchange.getAttribute(REQUEST_CONTEXT_ATTRIBUTE);
        return attribute instanceof RequestContextSnapshot attributeSnapshot ? attributeSnapshot : null;
    }

    static Mono<Void> writeError(
            ServerWebExchange exchange, HttpStatus status, ErrorCode errorCode, String message, String traceId) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.empty();
        }
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] payload = ApiResultJson.failure(errorCode, message, traceId)
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(payload);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }
}
