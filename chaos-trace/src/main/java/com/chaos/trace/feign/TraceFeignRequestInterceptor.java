package com.chaos.trace.feign;

import com.chaos.trace.TraceHeaders;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Target;
import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * OpenFeign trace 请求头透传拦截器。
 *
 * <p>实现类放在 chaos-trace（feign-core 为可选依赖），自动装配模块只负责注册 Bean：
 * 这样非 Spring Boot 场景也能直接复用，且自动装配模块不再承载业务实现。</p>
 *
 * <p>链路请求头发给所有目标；身份请求头（{@code X-User-Id}、{@code X-Tenant-Id}）只发给内网服务：
 * 走服务发现的客户端（{@code @FeignClient(name = "order-service")}，目标主机即服务名），
 * 以及显式登记的内部主机。{@code @FeignClient(url = "https://api.partner.com")} 这类指向外部地址的客户端
 * 不再带身份请求头，避免把当前用户和租户标识泄露给第三方。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TraceFeignRequestInterceptor implements RequestInterceptor {

    private final Set<String> identityHosts;

    /**
     * 创建只对服务发现目标透传身份请求头的拦截器。
     */
    public TraceFeignRequestInterceptor() {
        this(Set.of());
    }

    /**
     * 创建拦截器并登记额外允许接收身份请求头的主机。
     *
     * @param identityHosts 主机名（不含端口，忽略大小写）；以 {@code .} 开头表示域名后缀，例如 {@code .svc.cluster.local}
     * @since 4.4.0
     */
    public TraceFeignRequestInterceptor(Collection<String> identityHosts) {
        Set<String> hosts = new LinkedHashSet<>();
        if (identityHosts != null) {
            for (String host : identityHosts) {
                if (host != null && !host.isBlank()) {
                    hosts.add(host.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        this.identityHosts = Set.copyOf(hosts);
    }

    /**
     * 将当前 trace 上下文写入 Feign 出站请求头。
     */
    @Override
    public void apply(RequestTemplate template) {
        TraceHeaders.outgoingTrace().forEach(template::header);
        if (isInternalTarget(template.feignTarget())) {
            TraceHeaders.outgoingIdentity().forEach(template::header);
        }
    }

    /**
     * 目标是否属于内网服务：主机名等于客户端服务名（服务发现），或命中登记的内部主机。
     */
    boolean isInternalTarget(Target<?> target) {
        if (target == null) {
            return false;
        }
        String host = host(target.url());
        if (host.isEmpty()) {
            return false;
        }
        String name = target.name();
        if (name != null && host.equals(host(name.contains("://") ? name : "http://" + name))) {
            return true;
        }
        for (String allowed : identityHosts) {
            if (allowed.startsWith(".") ? host.endsWith(allowed) : host.equals(allowed)) {
                return true;
            }
        }
        return false;
    }

    private static String host(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String host = URI.create(url.trim()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }
}
