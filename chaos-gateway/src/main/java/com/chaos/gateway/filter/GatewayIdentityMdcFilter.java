package com.chaos.gateway.filter;

import com.chaos.trace.log.MdcKeys;
import com.chaos.trace.log.MdcSupport;
import java.util.Map;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 将认证成功后的 Gateway exchange 身份同步到当前日志 MDC。
 *
 * <p>采用 {@link Mono#defer} 在订阅线程同步组装下游过滤器链期间临时绑定用户与租户 MDC，
 * 并在组装返回后立即恢复当前线程原有 MDC，避免跨 Reactor 线程切换时污染 EventLoop 线程的 {@code ThreadLocal}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class GatewayIdentityMdcFilter implements GlobalFilter, Ordered {

    /**
     * 在内置认证过滤器之后执行，在路由转发之前建立日志上下文。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String userId = GatewayExchangeAttributes.authenticatedUserId(exchange);
        String tenantId = GatewayExchangeAttributes.authenticatedTenantId(exchange);
        if (userId.isBlank() && tenantId.isBlank()) {
            return chain.filter(exchange);
        }
        return Mono.defer(() -> {
            Map<String, String> previousMdc = MdcSupport.copy();
            try {
                MdcSupport.putIfNotBlank(MdcKeys.USER_ID, userId);
                MdcSupport.putIfNotBlank(MdcKeys.TENANT_ID, tenantId);
                return chain.filter(exchange);
            } finally {
                MdcSupport.restore(previousMdc);
            }
        });
    }

    /**
     * 返回过滤器执行顺序。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 31;
    }
}
