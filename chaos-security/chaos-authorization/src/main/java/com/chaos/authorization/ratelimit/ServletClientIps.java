package com.chaos.authorization.ratelimit;

import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * 认证端点从 Servlet 请求解析客户端 IP 的工具，与 token 端点登录上下文使用同一套可信代理规则。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServletClientIps {

    private ServletClientIps() {
    }

    /**
     * 基于可信代理解析客户端 IP；多行 {@code X-Forwarded-For} 按出现顺序合并为一条链路。
     *
     * @param resolver 可信代理客户端 IP 解析器
     * @param request 当前请求，可为 {@code null}
     * @return 客户端 IP；请求为空时返回 {@code null}
     */
    public static String resolve(ForwardedClientIpResolver resolver, HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Enumeration<String> headers = request.getHeaders("X-Forwarded-For");
        List<String> forwarded = headers == null
                ? List.of()
                : Collections.list(headers).stream()
                        .filter(value -> value != null && !value.isBlank())
                        .toList();
        return resolver.resolve(
                request.getRemoteAddr(),
                forwarded.isEmpty() ? null : String.join(",", forwarded),
                request.getHeader("X-Real-IP"));
    }
}
