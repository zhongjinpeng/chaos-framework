package com.chaos.tenant.reactive;

import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.CommonErrorCode;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.tenant.TenantDescriptor;
import com.chaos.tenant.access.RequireTenantAccess;
import com.chaos.tenant.access.TenantAccessAuthorizer;
import com.chaos.tenant.access.TenantAccessRequirement;
import com.chaos.tenant.access.TenantAccessRequirement.Denial;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 注解控制器的 {@code @RequireTenantAccess} 执行器，判定规则与 Servlet 的
 * {@code TenantPolicyAccessInterceptor} 一致。
 *
 * <p>WebFlux 没有处理器拦截器，因此在过滤器链末端先解析目标控制器方法再判定。解析失败（如 405、415）时交给
 * {@code DispatcherHandler} 产生同样的错误响应，业务方法不会执行。判定器可能访问数据库或 Redis，统一在弹性线程池执行；
 * 判定异常返回 503，不放行。函数式路由（{@code RouterFunction}）没有控制器方法，不受该注解约束。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveTenantPolicyWebFilter implements WebFilter, Ordered {

    private static final System.Logger LOG = System.getLogger(ReactiveTenantPolicyWebFilter.class.getName());

    private final Supplier<List<RequestMappingHandlerMapping>> handlerMappings;

    private final TenantAccessAuthorizer authorizer;

    private final boolean enforce;

    private final ChaosMetrics metrics;

    /**
     * 创建响应式租户策略过滤器。
     *
     * @param handlerMappings 注解控制器映射，首次请求时才获取
     * @param authorizer 策略判定器
     * @param enforce 是否拒绝；{@code false} 时只告警并放行，用于迁移观察
     * @param metrics 治理指标端口，可为 {@code null}
     */
    public ReactiveTenantPolicyWebFilter(
            Supplier<List<RequestMappingHandlerMapping>> handlerMappings,
            TenantAccessAuthorizer authorizer,
            boolean enforce,
            ChaosMetrics metrics) {
        this.handlerMappings = Objects.requireNonNull(handlerMappings, "handlerMappings must not be null");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
        this.enforce = enforce;
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
    }

    /**
     * 放在链尾，保证租户上下文已就绪，且其他过滤器改写路径后仍按最终路径判定。
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (HttpMethod.OPTIONS.equals(exchange.getRequest().getMethod())) {
            return chain.filter(exchange);
        }
        return resolveHandler(exchange)
                .map(ReactiveTenantPolicyWebFilter::resolveRequirement)
                .defaultIfEmpty(Optional.empty())
                .flatMap(requirement -> requirement.isEmpty()
                        ? chain.filter(exchange)
                        : enforce(exchange, chain, requirement.get()));
    }

    private Mono<HandlerMethod> resolveHandler(ServerWebExchange exchange) {
        return Flux.defer(() -> Flux.fromIterable(handlerMappings.get()))
                .concatMap(mapping -> mapping.getHandlerInternal(exchange))
                .next()
                .onErrorResume(ex -> Mono.empty());
    }

    /**
     * 解析控制器方法上的声明，方法级覆盖类级。
     */
    private static Optional<TenantAccessRequirement> resolveRequirement(HandlerMethod handlerMethod) {
        RequireTenantAccess access = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), RequireTenantAccess.class);
        if (access == null) {
            access = AnnotatedElementUtils.findMergedAnnotation(
                    handlerMethod.getBeanType(), RequireTenantAccess.class);
        }
        return Optional.ofNullable(access).map(TenantAccessRequirement::of);
    }

    private Mono<Void> enforce(
            ServerWebExchange exchange, WebFilterChain chain, TenantAccessRequirement requirement) {
        return Mono.deferContextual(context -> {
            RequestContextSnapshot snapshot = ReactiveTenantAccessWebFilter.resolveSnapshot(context, exchange);
            String tenantId = snapshot == null ? "" : snapshot.tenantId();
            String traceId = snapshot == null ? "" : snapshot.traceId();
            TenantDescriptor descriptor =
                    exchange.getAttribute(ReactiveTenantAccessWebFilter.TENANT_DESCRIPTOR_ATTRIBUTE);
            return Mono.fromCallable(() -> new Decision(requirement.evaluate(authorizer, tenantId, descriptor), false))
                    .subscribeOn(Schedulers.boundedElastic())
                    .onErrorResume(ex -> {
                        LOG.log(System.Logger.Level.ERROR,
                                "Tenant access policy evaluation failed for tenantId=" + tenantId, ex);
                        return Mono.just(new Decision(Optional.empty(), true));
                    })
                    .flatMap(decision -> {
                        if (decision.failed()) {
                            return ReactiveTenantAccessWebFilter.writeError(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                    CommonErrorCode.SERVICE_UNAVAILABLE,
                                    CommonErrorCode.SERVICE_UNAVAILABLE.message(), traceId);
                        }
                        if (decision.denial().isEmpty()) {
                            return chain.filter(exchange);
                        }
                        Denial denial = decision.denial().get();
                        metrics.increment(ChaosMeterNames.TENANT_DENIED,
                                ChaosMeterNames.TAG_SOURCE, "policy",
                                ChaosMeterNames.TAG_REASON, denial.reason());
                        LOG.log(System.Logger.Level.WARNING,
                                "Tenant access policy rejected: method={0}, path={1}, policy={2}, tenantId={3}",
                                exchange.getRequest().getMethod(), exchange.getRequest().getPath().value(),
                                denial.policyKey(), tenantId);
                        return enforce
                                ? ReactiveTenantAccessWebFilter.writeError(exchange, HttpStatus.FORBIDDEN,
                                        CommonErrorCode.FORBIDDEN, "tenant access denied", traceId)
                                : chain.filter(exchange);
                    });
        });
    }

    private record Decision(Optional<Denial> denial, boolean failed) {
    }
}
