package com.chaos.web.ratelimit;

import com.chaos.core.context.RequestContext;
import com.chaos.web.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.web.method.HandlerMethod;

/**
 * 默认限流 key 解析器。
 *
 * <p>维度：方法签名 + 租户 + 用户（已认证）或客户端 IP（匿名），支持通过 {@link RateLimit#dimension()} 显式指定。</p>
 *
 * <p>客户端 IP 通过 {@link ClientIpResolver} 基于可信代理解析。原实现直接取 {@code X-Forwarded-For}
 * 第一个值，攻击者每次请求更换伪造 IP 即可完全绕过限流，并快速制造海量 key 撑爆本地限流器。
 * 用户和租户来自 {@link RequestContext}，其身份请求头默认不被信任，不能再被伪造。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultRateLimitKeyResolver implements RateLimitKeyResolver {

    private final ClientIpResolver clientIpResolver;

    /**
     * 创建不信任任何代理的解析器，客户端 IP 取直连地址。
     */
    public DefaultRateLimitKeyResolver() {
        this(new ClientIpResolver());
    }

    /**
     * 使用指定客户端 IP 解析器创建限流 key 解析器。
     *
     * @param clientIpResolver 客户端 IP 解析器
     */
    public DefaultRateLimitKeyResolver(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
    }

    @Override
    public String resolve(HttpServletRequest request, HandlerMethod handlerMethod) {
        RateLimit.Dimension configured = resolveConfiguredDimension(handlerMethod);
        String methodPrefix = handlerMethod.getBeanType().getName() + "#" + handlerMethod.getMethod().getName();
        String tenantId = RequestContext.tenantId();
        String userId = RequestContext.userId();
        return switch (configured) {
            case IP -> methodPrefix + ":ip=" + clientIpResolver.resolve(request);
            case TENANT -> methodPrefix + ":tenant=" + (tenantId.isBlank() ? "ip:" + clientIpResolver.resolve(request) : tenantId);
            case USER -> methodPrefix + ":tenant=" + tenantId + ":user="
                    + (userId.isBlank() ? "ip:" + clientIpResolver.resolve(request) : userId);
            case AUTO -> {
                String principal = userId.isBlank() ? "ip:" + clientIpResolver.resolve(request) : "user:" + userId;
                yield methodPrefix + ":tenant=" + tenantId + ":principal=" + principal;
            }
        };
    }

    @Override
    public String dimension(HttpServletRequest request, HandlerMethod handlerMethod) {
        RateLimit.Dimension configured = resolveConfiguredDimension(handlerMethod);
        return switch (configured) {
            case IP -> "ip";
            case USER -> "user";
            case TENANT -> "tenant";
            case AUTO -> {
                if (!RequestContext.userId().isBlank()) {
                    yield "user";
                }
                if (!RequestContext.tenantId().isBlank()) {
                    yield "tenant";
                }
                yield "ip";
            }
        };
    }

    private static RateLimit.Dimension resolveConfiguredDimension(HandlerMethod handlerMethod) {
        if (handlerMethod == null) {
            return RateLimit.Dimension.AUTO;
        }
        RateLimit annotation = handlerMethod.getMethodAnnotation(RateLimit.class);
        if (annotation == null) {
            annotation = handlerMethod.getBeanType().getAnnotation(RateLimit.class);
        }
        return annotation == null || annotation.dimension() == null ? RateLimit.Dimension.AUTO : annotation.dimension();
    }
}
