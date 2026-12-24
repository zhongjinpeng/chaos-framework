package com.chaos.authorization.grant;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 令牌端点对 {@code user_ip} 参数的处理：只有可信客户端可以代终端用户上报 IP。
 *
 * @author Michael
 * @since 4.4.0
 */
final class TrustedUserIps {

    /**
     * 终端用户 IP 的请求参数名，与发码接口一致。
     */
    static final String USER_IP = "user_ip";

    private static final String IP = "ip";

    /**
     * IPv6 文本形式最长 45 个字符。
     */
    private static final int MAX_LENGTH = 45;

    /**
     * 只接受 IP 字面量里会出现的字符，不做域名解析。
     */
    private static final Pattern IP_LITERAL = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private TrustedUserIps() {
    }

    /**
     * 规范化客户端名单：去掉空项与首尾空格。
     */
    static Set<String> normalize(Collection<String> clientIds) {
        if (clientIds == null || clientIds.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String clientId : clientIds) {
            if (clientId != null && !clientId.isBlank()) {
                normalized.add(clientId.trim());
            }
        }
        return Set.copyOf(normalized);
    }

    /**
     * 可信客户端带了合法的 {@code user_ip} 时，返回把 {@code ip} 换成它的参数副本；否则原样返回。
     *
     * @param parameters 令牌请求参数，其中 {@code ip} 已由服务端按可信代理解析
     * @param clientId 已通过认证的客户端 ID
     * @param trustedClients 可信客户端名单
     * @return 登录处理器、登录上下文使用的参数
     */
    static Map<String, Object> apply(Map<String, Object> parameters, String clientId, Set<String> trustedClients) {
        String userIp = resolve(parameters, clientId, trustedClients);
        if (userIp == null) {
            return parameters;
        }
        Map<String, Object> effective = new LinkedHashMap<>(parameters);
        effective.put(IP, userIp);
        return effective;
    }

    /**
     * 解析可信客户端上报的终端用户 IP。
     *
     * @return 终端用户 IP；客户端不可信、未传或格式不合法时返回 {@code null}
     */
    static String resolve(Map<String, Object> parameters, String clientId, Set<String> trustedClients) {
        if (parameters == null || clientId == null || trustedClients == null || !trustedClients.contains(clientId)) {
            return null;
        }
        if (!(parameters.get(USER_IP) instanceof String text)) {
            return null;
        }
        String candidate = text.trim();
        if (candidate.isEmpty() || candidate.length() > MAX_LENGTH || !IP_LITERAL.matcher(candidate).matches()) {
            return null;
        }
        return candidate;
    }
}
