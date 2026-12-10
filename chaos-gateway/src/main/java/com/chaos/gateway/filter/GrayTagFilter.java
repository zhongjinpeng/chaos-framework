package com.chaos.gateway.filter;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.ContextIdentifiers;
import com.chaos.gateway.config.ChaosGatewayProperties;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Gateway 灰度标签防伪与染色过滤器。
 *
 * <p>执行顺序位于身份认证与租户治理之后、路由负载均衡之前：</p>
 * <ul>
 *     <li>当 {@code chaos.gateway.gray-enabled=false} 时，显式剥离所有入站 {@code X-Gray-Tag} 请求头；</li>
 *     <li>当 {@code chaos.gateway.gray-enabled=true} 时，默认不信任外部自带的 {@code X-Gray-Tag}
 *     （除非显式开启 {@code chaos.gateway.gray.allow-external-gray-tag=true}），优先按租户、用户、路径与请求头规则计算目标灰度标签，
 *     通过标识符安全清洗后注入下游 {@code X-Gray-Tag} 请求头供 LoadBalancer 及下游微服务消费。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class GrayTagFilter implements GlobalFilter, Ordered {

    /**
     * 位于认证（+30）、租户（+34）、粗粒度鉴权（+35）和限流（+40）之后，路由与负载均衡（10000+）之前。
     */
    public static final int FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 45;

    private final ChaosGatewayProperties properties;

    /**
     * 创建灰度标签过滤器。
     *
     * @param properties 网关配置属性
     */
    public GrayTagFilter(ChaosGatewayProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
    }

    /**
     * 执行灰度请求头防伪剥离与规则染色。
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.isGrayEnabled()) {
            return stripGrayHeaderIfPresent(exchange, chain);
        }
        String resolvedTag = resolveGrayTag(exchange);
        if (resolvedTag.isEmpty()) {
            exchange.getAttributes().remove(GatewayExchangeAttributes.GRAY_TAG);
            return stripGrayHeaderIfPresent(exchange, chain);
        }
        exchange.getAttributes().put(GatewayExchangeAttributes.GRAY_TAG, resolvedTag);
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(ChaosHeaders.GRAY_TAG, resolvedTag))
                .build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    /**
     * 返回过滤器执行顺序。
     */
    @Override
    public int getOrder() {
        return FILTER_ORDER;
    }

    private Mono<Void> stripGrayHeaderIfPresent(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!exchange.getRequest().getHeaders().containsHeader(ChaosHeaders.GRAY_TAG)) {
            return chain.filter(exchange);
        }
        ServerHttpRequest stripped = exchange.getRequest().mutate()
                .headers(headers -> headers.remove(ChaosHeaders.GRAY_TAG))
                .build();
        return chain.filter(exchange.mutate().request(stripped).build());
    }

    private String resolveGrayTag(ServerWebExchange exchange) {
        ChaosGatewayProperties.Gray gray = properties.getGray();
        String ruleTag = matchRuleTag(exchange, gray.getRules());
        if (!ruleTag.isEmpty()) {
            return ruleTag;
        }
        if (gray.isAllowExternalGrayTag()) {
            String external = GatewayExchangeAttributes.clientHeader(exchange, ChaosHeaders.GRAY_TAG);
            return ContextIdentifiers.sanitizeIdentifier("grayTag", external);
        }
        return "";
    }

    private String matchRuleTag(ServerWebExchange exchange, List<ChaosGatewayProperties.GrayRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return "";
        }
        String tenantId = GatewayExchangeAttributes.authenticatedTenantId(exchange);
        String userId = GatewayExchangeAttributes.authenticatedUserId(exchange);
        String path = exchange.getRequest().getURI().getPath();
        for (ChaosGatewayProperties.GrayRule rule : rules) {
            if (rule == null) {
                continue;
            }
            String sanitizedTag = ContextIdentifiers.sanitizeIdentifier("grayTag", rule.getTag());
            if (sanitizedTag.isEmpty()) {
                continue;
            }
            if (matchesRule(exchange, rule, tenantId, userId, path)) {
                return sanitizedTag;
            }
        }
        return "";
    }

    private boolean matchesRule(
            ServerWebExchange exchange,
            ChaosGatewayProperties.GrayRule rule,
            String tenantId,
            String userId,
            String path) {
        List<String> tenants = rule.getTenants();
        List<String> users = rule.getUsers();
        Map<String, String> headers = rule.getHeaders();
        String pathPattern = rule.getPathPattern();
        boolean hasPath = pathPattern != null && !pathPattern.isBlank();
        boolean hasTenants = tenants != null && !tenants.isEmpty();
        boolean hasUsers = users != null && !users.isEmpty();
        boolean hasHeaders = headers != null && !headers.isEmpty();

        if (!hasPath && !hasTenants && !hasUsers && !hasHeaders) {
            return false;
        }
        if (hasPath && !GatewayWhitelistMatcher.matches(pathPattern.trim(), path)) {
            return false;
        }
        if (hasTenants && (tenantId.isBlank() || !tenants.contains(tenantId))) {
            return false;
        }
        if (hasUsers && (userId.isBlank() || !users.contains(userId))) {
            return false;
        }
        if (hasHeaders && !matchesHeaders(exchange, headers)) {
            return false;
        }
        return true;
    }

    private boolean matchesHeaders(ServerWebExchange exchange, Map<String, String> expectedHeaders) {
        for (Map.Entry<String, String> entry : expectedHeaders.entrySet()) {
            String headerName = entry.getKey();
            if (headerName == null || headerName.isBlank()) {
                return false;
            }
            String actual = exchange.getRequest().getHeaders().getFirst(headerName.trim());
            if (actual == null) {
                return false;
            }
            String expected = entry.getValue() == null ? "" : entry.getValue().trim();
            String trimmedActual = actual.trim();
            if ("*".equals(expected)) {
                if (trimmedActual.isEmpty()) {
                    return false;
                }
            } else if (!expected.equals(trimmedActual)) {
                return false;
            }
        }
        return true;
    }
}
