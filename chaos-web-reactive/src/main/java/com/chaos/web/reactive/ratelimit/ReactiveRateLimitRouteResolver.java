package com.chaos.web.reactive.ratelimit;

import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 限流计数使用的路由标识解析器。
 *
 * <p>限流 key 不能直接使用原始请求路径：{@code /orders/1}、{@code /orders/2} 会各自计数，
 * 换一个路径变量就能绕过限流，随机路径还会撑爆本地 LRU 与 Redis 中的计数 key。
 * 解析器应返回与路径变量无关的稳定标识（例如处理方法签名或路由模式）；无法解析时返回空，
 * 由过滤器归入同一个兜底桶。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
@FunctionalInterface
public interface ReactiveRateLimitRouteResolver {

    /**
     * 解析当前请求的路由标识。
     *
     * @param exchange 当前请求
     * @return 路由标识；无法解析时为空
     */
    Mono<String> resolve(ServerWebExchange exchange);

    /**
     * 解析当前请求命中的控制器方法，用于读取 {@link RateLimit} 注解。
     *
     * @param exchange 当前请求
     * @return 控制器方法；函数式路由或无法解析时为空
     * @since 4.4.0
     */
    default Mono<HandlerMethod> resolveHandlerMethod(ServerWebExchange exchange) {
        return Mono.empty();
    }
}
