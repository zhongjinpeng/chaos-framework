package com.chaos.gateway.nacos;

import java.net.URI;
import java.util.Collection;
import java.util.Locale;
import tools.jackson.dataformat.yaml.YAMLMapper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.handler.predicate.PredicateDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.util.StringUtils;

/**
 * 解析 Nacos 中的 Gateway 路由定义。
 *
 * @author Michael
 * @since 1.0.0
 */
public class NacosRouteDefinitionParser {

    /**
     * 默认允许的路由目标协议：服务发现与 HTTP / WebSocket。
     *
     * @since 4.4.0
     */
    public static final Set<String> DEFAULT_ALLOWED_SCHEMES = Set.of("lb", "http", "https", "ws", "wss");

    private final ObjectMapper objectMapper;

    private final Set<String> allowedSchemes;

    private final Set<String> allowedHosts;

    public NacosRouteDefinitionParser() {
        this(DEFAULT_ALLOWED_SCHEMES, Set.of());
    }

    /**
     * 创建限定路由目标的解析器。
     *
     * <p>能写 Nacos 路由配置的人可以让网关把请求转发到任意地址。限定协议挡住 {@code forward:}、{@code file:} 等
     * 非预期目标；配置主机白名单后，{@code http(s)} / {@code ws(s)} 直连目标只能指向登记的主机，
     * 挡住云元数据地址（169.254.169.254）和任意内网主机。{@code lb://} 目标由服务发现解析，不受主机白名单约束。</p>
     *
     * @param allowedSchemes 允许的 URI 协议，忽略大小写；为空时使用 {@link #DEFAULT_ALLOWED_SCHEMES}
     * @param allowedHosts 直连目标允许的主机名，忽略大小写，以 {@code .} 开头表示域名后缀；为空时不限制
     * @since 4.4.0
     */
    public NacosRouteDefinitionParser(Collection<String> allowedSchemes, Collection<String> allowedHosts) {
        this(YAMLMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build(), allowedSchemes, allowedHosts);
    }

    NacosRouteDefinitionParser(ObjectMapper objectMapper) {
        this(objectMapper, DEFAULT_ALLOWED_SCHEMES, Set.of());
    }

    private NacosRouteDefinitionParser(
            ObjectMapper objectMapper, Collection<String> allowedSchemes, Collection<String> allowedHosts) {
        this.objectMapper = objectMapper;
        Set<String> schemes = normalize(allowedSchemes);
        this.allowedSchemes = schemes.isEmpty() ? DEFAULT_ALLOWED_SCHEMES : schemes;
        this.allowedHosts = normalize(allowedHosts);
    }

    private static Set<String> normalize(Collection<String> values) {
        Set<String> normalized = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (StringUtils.hasText(value)) {
                    normalized.add(value.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return Set.copyOf(normalized);
    }

    private void validateUri(RouteDefinition route) {
        URI uri = route.getUri();
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!allowedSchemes.contains(scheme)) {
            throw new IllegalArgumentException("Gateway route uri scheme is not allowed: " + route.getId()
                    + " (scheme=" + scheme + ", allowed=" + allowedSchemes + ")");
        }
        if ("lb".equals(scheme) || allowedHosts.isEmpty()) {
            return;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        for (String allowed : allowedHosts) {
            if (allowed.startsWith(".") ? host.endsWith(allowed) : host.equals(allowed)) {
                return;
            }
        }
        throw new IllegalArgumentException("Gateway route uri host is not allowed: " + route.getId()
                + " (host=" + host + ")");
    }

    /**
     * 解析配置内容。
     *
     * @param content Nacos 配置内容
     * @return 路由定义列表
     */
    public List<RouteDefinition> parse(String content) {
        if (!StringUtils.hasText(content)) {
            return List.of();
        }
        try {
            RouteDefinitionDocument document = objectMapper.readValue(content, RouteDefinitionDocument.class);
            List<RouteDefinition> routes = document.getRoutes();
            if (routes == null) {
                routes = List.of();
            }
            validate(routes);
            return List.copyOf(routes);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to parse Nacos gateway routes", ex);
        }
    }

    private void validate(List<RouteDefinition> routes) {
        Set<String> routeIds = new LinkedHashSet<>();
        for (RouteDefinition route : routes) {
            if (route == null) {
                throw new IllegalArgumentException("Gateway route must not be null");
            }
            if (!StringUtils.hasText(route.getId())) {
                throw new IllegalArgumentException("Gateway route id must not be blank");
            }
            if (!routeIds.add(route.getId())) {
                throw new IllegalArgumentException("Duplicate gateway route id: " + route.getId());
            }
            if (route.getUri() == null) {
                throw new IllegalArgumentException("Gateway route uri must not be null: " + route.getId());
            }
            validateUri(route);
            if (route.getMetadata() == null) {
                route.setMetadata(new LinkedHashMap<>());
            }
            validatePredicates(route);
            validateFilters(route);
        }
    }

    private void validatePredicates(RouteDefinition route) {
        List<PredicateDefinition> predicates = route.getPredicates();
        if (predicates == null || predicates.isEmpty()) {
            throw new IllegalArgumentException("Gateway route predicates must not be empty: " + route.getId());
        }
        for (PredicateDefinition predicate : predicates) {
            if (predicate == null || !StringUtils.hasText(predicate.getName())) {
                throw new IllegalArgumentException("Gateway route predicate name must not be blank: " + route.getId());
            }
            if (predicate.getArgs() == null) {
                predicate.setArgs(new LinkedHashMap<>());
            }
        }
    }

    private void validateFilters(RouteDefinition route) {
        List<FilterDefinition> filters = route.getFilters();
        if (filters == null) {
            route.setFilters(new ArrayList<>());
            return;
        }
        for (FilterDefinition filter : filters) {
            if (filter == null || !StringUtils.hasText(filter.getName())) {
                throw new IllegalArgumentException("Gateway route filter name must not be blank: " + route.getId());
            }
            if (filter.getArgs() == null) {
                filter.setArgs(new LinkedHashMap<>());
            }
        }
    }

    static class RouteDefinitionDocument {

        private List<RouteDefinition> routes = new ArrayList<>();

        public List<RouteDefinition> getRoutes() {
            return routes;
        }

        public void setRoutes(List<RouteDefinition> routes) {
            this.routes = routes == null ? new ArrayList<>() : routes;
        }
    }
}
