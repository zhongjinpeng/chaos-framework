package com.chaos.http.client;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 判断出站请求的目标是否属于内网服务，决定是否隐式透传身份请求头（{@code X-User-Id}、{@code X-Tenant-Id}）。
 *
 * <p>链路请求头发给所有目标；身份请求头只发给内网服务，避免把当前用户和租户标识泄露给第三方地址。规则与
 * {@code TraceFeignRequestInterceptor} 一致：服务发现目标加显式登记的内部主机。按地址构造的客户端没有"服务名"，
 * 这里把下列地址形式视为服务发现目标：</p>
 * <ul>
 *     <li>不含 {@code .} 的主机名（注册中心服务名、Kubernetes 同命名空间 Service、Compose 服务名、{@code localhost}）；</li>
 *     <li>以 {@code .svc} 或 {@code .svc.cluster.local} 结尾的 Kubernetes Service 域名；</li>
 *     <li>回环与私有网段的 IP 字面量（{@code 127.0.0.0/8}、{@code 10.0.0.0/8}、{@code 172.16.0.0/12}、
 *     {@code 192.168.0.0/16}、{@code ::1}）。</li>
 * </ul>
 * <p>其余主机（例如 {@code iam.corp.example.com}）需要显式登记后才会收到身份请求头。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class IdentityHeaderTargets {

    private static final IdentityHeaderTargets DEFAULTS = new IdentityHeaderTargets(Set.of());

    private final Set<String> hosts;

    private IdentityHeaderTargets(Set<String> hosts) {
        this.hosts = hosts;
    }

    /**
     * 只把服务发现形式的地址视为内网服务。
     *
     * @return 默认规则
     */
    public static IdentityHeaderTargets defaults() {
        return DEFAULTS;
    }

    /**
     * 在默认规则之外登记额外的内部主机。
     *
     * @param hosts 主机名（不含端口，忽略大小写）；以 {@code .} 开头表示域名后缀，例如 {@code .corp.example.com}
     * @return 包含额外主机的规则
     */
    public static IdentityHeaderTargets withHosts(Collection<String> hosts) {
        Set<String> normalized = new LinkedHashSet<>();
        if (hosts != null) {
            for (String host : hosts) {
                if (host != null && !host.isBlank()) {
                    normalized.add(host.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return normalized.isEmpty() ? DEFAULTS : new IdentityHeaderTargets(Set.copyOf(normalized));
    }

    /**
     * 目标地址是否属于内网服务。
     *
     * @param target 请求地址
     * @return 属于内网服务时为 {@code true}；地址为空或没有主机时为 {@code false}
     */
    public boolean isInternal(URI target) {
        if (target == null || target.getHost() == null) {
            return false;
        }
        String host = target.getHost().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty()) {
            return false;
        }
        for (String allowed : hosts) {
            if (allowed.startsWith(".") ? host.endsWith(allowed) : host.equals(allowed)) {
                return true;
            }
        }
        if (host.indexOf(':') >= 0) {
            return "::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host);
        }
        int[] ipv4 = ipv4(host);
        if (ipv4 != null) {
            return ipv4[0] == 127
                    || ipv4[0] == 10
                    || (ipv4[0] == 172 && ipv4[1] >= 16 && ipv4[1] <= 31)
                    || (ipv4[0] == 192 && ipv4[1] == 168);
        }
        return host.indexOf('.') < 0 || host.endsWith(".svc") || host.endsWith(".svc.cluster.local");
    }

    private static int[] ipv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            for (int j = 0; j < part.length(); j++) {
                if (!Character.isDigit(part.charAt(j))) {
                    return null;
                }
            }
            octets[i] = Integer.parseInt(part);
            if (octets[i] > 255) {
                return null;
            }
        }
        return octets;
    }
}
