package com.chaos.web.reactive.filter;

import com.chaos.core.context.RequestContextAttributes;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.trace.TracePropagationContext;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 在 WebFlux 响应式链路中读写 {@link RequestContextSnapshot} 与 {@link TracePropagationContext} 的工具。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveRequestContext {

    /**
     * {@link ServerWebExchange} 属性中保存当前请求快照的主键。
     */
    public static final String EXCHANGE_ATTRIBUTE = RequestContextSnapshot.class.getName();

    /**
     * 与 {@code chaos-tenant} 等跨模块响应式过滤器对齐的兼容交换属性键。
     */
    public static final String COMPAT_EXCHANGE_ATTRIBUTE = "com.chaos.web.reactive.requestContext";

    /**
     * {@link ServerWebExchange} 属性中保存 W3C 传播上下文的键。
     */
    public static final String PROPAGATION_ATTRIBUTE = TracePropagationContext.class.getName();

    /**
     * 前置过滤器已完成认证的标记，Bearer 认证过滤器据此放行；只能由服务端代码写入。
     */
    public static final String PRE_AUTHENTICATED_ATTRIBUTE =
            ReactiveRequestContext.class.getName() + ".preAuthenticated";

    private ReactiveRequestContext() {
    }

    /**
     * 从当前 Reactor Context 读取请求上下文快照。
     *
     * @return 当前快照 Mono；不存在时为空
     */
    public static Mono<RequestContextSnapshot> current() {
        return Mono.deferContextual(ctx -> ctx.hasKey(RequestContextSnapshot.class)
                ? Mono.just(ctx.get(RequestContextSnapshot.class))
                : Mono.empty());
    }

    /**
     * 从当前 Reactor Context 读取 W3C 跨进程传播上下文。
     *
     * @return 传播上下文 Mono；不存在时为空
     */
    public static Mono<TracePropagationContext> currentPropagation() {
        return Mono.deferContextual(ctx -> ctx.hasKey(TracePropagationContext.class)
                ? Mono.just(ctx.get(TracePropagationContext.class))
                : Mono.empty());
    }

    /**
     * 将请求快照写入 {@link ServerWebExchange} 属性，同时同步身份与灰度属性键。
     *
     * @param exchange 当前请求交换对象
     * @param snapshot 请求上下文快照
     */
    public static void putInExchange(ServerWebExchange exchange, RequestContextSnapshot snapshot) {
        if (exchange == null || snapshot == null) {
            return;
        }
        exchange.getAttributes().put(EXCHANGE_ATTRIBUTE, snapshot);
        exchange.getAttributes().put(COMPAT_EXCHANGE_ATTRIBUTE, snapshot);
        if (!snapshot.userId().isBlank()) {
            exchange.getAttributes().put(RequestContextAttributes.USER_ID, snapshot.userId());
        }
        if (!snapshot.tenantId().isBlank()) {
            exchange.getAttributes().put(RequestContextAttributes.TENANT_ID, snapshot.tenantId());
        }
        if (!snapshot.grayTag().isBlank()) {
            exchange.getAttributes().put(RequestContextAttributes.GRAY_TAG, snapshot.grayTag());
        }
    }

    /**
     * 从 {@link ServerWebExchange} 读取请求快照（可能为 {@code null}）。
     *
     * @param exchange 当前请求交换对象
     * @return 请求快照，不存在时为 {@code null}
     */
    public static RequestContextSnapshot fromExchange(ServerWebExchange exchange) {
        if (exchange == null) {
            return null;
        }
        Object primary = exchange.getAttribute(EXCHANGE_ATTRIBUTE);
        if (primary instanceof RequestContextSnapshot snapshot) {
            return snapshot;
        }
        Object compat = exchange.getAttribute(COMPAT_EXCHANGE_ATTRIBUTE);
        if (compat instanceof RequestContextSnapshot snapshot) {
            return snapshot;
        }
        return null;
    }

    /**
     * 从 {@link ServerWebExchange} 读取 W3C 跨进程传播上下文（不存在时返回空传播上下文）。
     *
     * @param exchange 当前请求交换对象
     * @return 传播上下文
     */
    public static TracePropagationContext propagationFromExchange(ServerWebExchange exchange) {
        if (exchange == null) {
            return TracePropagationContext.empty();
        }
        Object attr = exchange.getAttribute(PROPAGATION_ATTRIBUTE);
        return attr instanceof TracePropagationContext propagation ? propagation : TracePropagationContext.empty();
    }

    /**
     * 提取当前请求的 traceId（不存在时返回空字符串）。
     *
     * @param exchange 当前请求交换对象
     * @return traceId
     */
    public static String traceId(ServerWebExchange exchange) {
        RequestContextSnapshot snapshot = fromExchange(exchange);
        return snapshot == null || snapshot.traceId() == null ? "" : snapshot.traceId();
    }
}
