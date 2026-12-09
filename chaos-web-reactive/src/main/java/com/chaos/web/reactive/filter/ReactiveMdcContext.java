package com.chaos.web.reactive.filter;

import com.chaos.core.context.RequestContextSnapshot;
import org.springframework.web.server.ServerWebExchange;

/**
 * 写入 Reactor {@code Context} 的单个请求 MDC 状态，由 {@link ReactiveMdcThreadLocalAccessor} 在线程切换后恢复到 SLF4J MDC。
 *
 * <p>恢复时总是优先读取 {@link ServerWebExchange} 上最新的请求快照（认证等后续过滤器可能更新用户、租户），
 * 读不到时才使用建立时的兜底快照。本类不依赖 Micrometer Context Propagation，可以被过滤器直接引用。</p>
 *
 * @param exchange 当前请求交换对象
 * @param fallback 兜底请求快照
 * @param clientIp 客户端 IP
 * @author Michael
 * @since 1.0.0
 */
public record ReactiveMdcContext(ServerWebExchange exchange, RequestContextSnapshot fallback, String clientIp) {

    /**
     * Reactor {@code Context} 与 {@code ContextRegistry} 中使用的 key。
     */
    public static final String KEY = "chaos.reactive.mdc";

    /**
     * 将本请求的上下文写入当前线程 MDC。
     */
    public void applyToMdc() {
        ReactiveTraceWebFilter.syncMdc(exchange, fallback, clientIp);
    }
}
