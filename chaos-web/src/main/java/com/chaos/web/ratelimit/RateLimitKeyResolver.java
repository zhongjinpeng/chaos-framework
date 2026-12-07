package com.chaos.web.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.method.HandlerMethod;

/**
 * Web 限流 key 解析器。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface RateLimitKeyResolver {

    /**
     * 根据请求和处理方法生成限流 key。
     *
     * @param request 当前 HTTP 请求
     * @param handlerMethod 目标控制器方法
     * @return 限流 key
     */
    String resolve(HttpServletRequest request, HandlerMethod handlerMethod);

    /**
     * 返回当前限流 key 对应的低基数指标维度标签（如 {@code ip}、{@code user}、{@code tenant}、{@code custom}）。
     *
     * @param request 当前 HTTP 请求
     * @param handlerMethod 目标控制器方法
     * @return 低基数维度标签，自定义实现默认返回 {@code custom}
     */
    default String dimension(HttpServletRequest request, HandlerMethod handlerMethod) {
        return "custom";
    }
}
