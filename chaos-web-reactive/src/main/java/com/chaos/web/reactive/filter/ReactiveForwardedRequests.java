package com.chaos.web.reactive.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.net.ForwardedClientIpResolver;
import java.net.InetSocketAddress;
import org.springframework.http.HttpHeaders;
import org.springframework.web.server.ServerWebExchange;

/**
 * WebFlux 请求的直连地址与客户端 IP 解析工具。
 *
 * <p>集中处理 {@link ServerWebExchange} 到 {@link ForwardedClientIpResolver} 的适配，保证 Trace、限流等过滤器
 * 对"谁是可信代理、真实客户端 IP 是什么"的判定一致。只信任可信代理追加的 {@code X-Forwarded-For} 条目，
 * 客户端自带的转发头不会改变解析结果。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ReactiveForwardedRequests {

    private ReactiveForwardedRequests() {
    }

    /**
     * 返回请求的直连对端 IP。
     *
     * @param exchange 当前请求
     * @return 直连 IP 字面量；无法获取时返回空字符串
     */
    public static String remoteAddress(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "";
        }
        return remote.getAddress().getHostAddress();
    }

    /**
     * 解析真实客户端 IP：直连地址属于可信代理时才采信转发头。
     *
     * @param exchange 当前请求
     * @param resolver 可信代理解析器
     * @return 客户端 IP；无法确定时返回空字符串
     */
    public static String clientIp(ServerWebExchange exchange, ForwardedClientIpResolver resolver) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        return resolver.resolve(
                remoteAddress(exchange),
                // 代理可能追加独立的一行 X-Forwarded-For，必须按顺序合并全部行，不能只取可被客户端伪造的第一行
                ForwardedClientIpResolver.joinHeaderValues(headers.get(ChaosHeaders.X_FORWARDED_FOR)),
                headers.getFirst("X-Real-IP"));
    }
}
