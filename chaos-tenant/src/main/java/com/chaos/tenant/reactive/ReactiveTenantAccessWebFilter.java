package com.chaos.tenant.reactive;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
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
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * WebFlux 响应式服务的租户状态校验过滤器。
 *
 * <p>在响应式追踪与认证过滤器之后执行，从 Reactor {@code Context} 或 {@link ServerWebExchange} 属性中读取
 * {@link RequestContextSnapshot} 的租户标识，经 {@link TenantAccessValidator} 校验通过后将 {@link TenantDescriptor}
 * 写入 Reactor {@code Context} 与请求属性。</p>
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

    private final TenantAccessValidator validator;

    private final List<String> excludePaths;

    private final ChaosMetrics metrics;

    /**
     * 创建响应式租户校验过滤器。
     *
     * @param validator 租户访问校验器
     * @param excludePaths 免校验路径（Ant 风格）
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public ReactiveTenantAccessWebFilter(
            TenantAccessValidator validator, List<String> excludePaths, ChaosMetrics metrics) {
        this.validator = Objects.requireNonNull(validator, "validator must not be null");
        this.excludePaths = excludePaths == null ? List.of() : List.copyOf(excludePaths);
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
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
            RequestContextSnapshot snapshot = ctx.getOrDefault(RequestContextSnapshot.class, null);
            if (snapshot == null) {
                Object attr = exchange.getAttribute(REQUEST_CONTEXT_ATTRIBUTE);
                if (attr instanceof RequestContextSnapshot attrSnapshot) {
                    snapshot = attrSnapshot;
                }
            }
            String tenantId = snapshot == null ? "" : snapshot.tenantId();
            String traceId = snapshot == null ? "" : snapshot.traceId();
            TenantAccessDecision decision = validator.validate(tenantId);
            if (!decision.allowed()) {
                metrics.increment(ChaosMeterNames.TENANT_DENIED,
                        ChaosMeterNames.TAG_SOURCE, "web-reactive",
                        ChaosMeterNames.TAG_REASON, denialReason(decision));
                return writeForbidden(exchange, traceId);
            }
            TenantDescriptor descriptor = decision.tenant();
            if (!descriptor.tenantId().isBlank()) {
                exchange.getAttributes().put(TENANT_DESCRIPTOR_ATTRIBUTE, descriptor);
                return chain.filter(exchange)
                        .contextWrite(context -> context.put(TenantDescriptor.class, descriptor));
            }
            return chain.filter(exchange);
        });
    }

    private boolean shouldExclude(ServerWebExchange exchange) {
        if (excludePaths.isEmpty()) {
            return false;
        }
        String rawUri = exchange.getRequest().getURI().getRawPath();
        if (rawUri == null || rawUri.indexOf(';') >= 0 || rawUri.indexOf('\\') >= 0) {
            return false;
        }
        String lowerRaw = rawUri.toLowerCase(Locale.ROOT);
        if (lowerRaw.contains("..") || lowerRaw.contains("%2e") || lowerRaw.contains("%2f") || lowerRaw.contains("%25")) {
            return false;
        }
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (path.isEmpty() || path.contains("//")) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return excludePaths.stream().anyMatch(pattern -> PATH_MATCHER.match(pattern, path));
    }

    private static String denialReason(TenantAccessDecision decision) {
        String tenantId = decision.tenant().tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return "missing";
        }
        return decision.tenant().status() == null
                ? "unknown"
                : decision.tenant().status().name().toLowerCase(Locale.ROOT);
    }

    private static Mono<Void> writeForbidden(ServerWebExchange exchange, String traceId) {
        exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] payload = ApiResultJson.failure(CommonErrorCode.FORBIDDEN, "tenant access denied", traceId)
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(payload);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }
}
