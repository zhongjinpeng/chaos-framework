package com.chaos.authorization.grant;

import com.chaos.authorization.session.AuthorizationSessionParameterNames;
import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * 自定义 grant_type token 请求转换器。
 *
 * <p>登录上下文中的 {@code ip}、{@code user_agent} 由服务端从连接和请求头推导，始终覆盖客户端同名表单参数，
 * 避免客户端伪造登录 IP 绕过按 IP 的风控与审计。客户端 IP 通过 {@link ForwardedClientIpResolver} 解析：
 * 只有直连对端命中可信代理时才采纳 {@code X-Forwarded-For} / {@code X-Real-IP}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ChaosGrantAuthenticationConverter implements AuthenticationConverter {

    private static final String IP = "ip";

    private static final String USER_AGENT = "user_agent";

    private final Map<String, ChaosGrantAuthenticationHandler> handlers;

    private final ForwardedClientIpResolver clientIpResolver;

    /**
     * 创建不信任任何代理的自定义 grant_type 请求转换器：客户端 IP 取直连对端地址。
     */
    public ChaosGrantAuthenticationConverter(List<ChaosGrantAuthenticationHandler> handlers) {
        this(handlers, new ForwardedClientIpResolver());
    }

    /**
     * 创建自定义 grant_type 请求转换器。
     *
     * @param handlers 自定义 grant_type 处理器
     * @param clientIpResolver 基于可信代理的客户端 IP 解析器
     */
    public ChaosGrantAuthenticationConverter(
            List<ChaosGrantAuthenticationHandler> handlers,
            ForwardedClientIpResolver clientIpResolver) {
        this.handlers = new LinkedHashMap<>();
        handlers.forEach(handler -> this.handlers.put(handler.grantType().getValue(), handler));
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
    }

    /**
     * 将 token 端点请求转换为 {@link ChaosGrantAuthenticationToken}。
     */
    @Override
    public Authentication convert(HttpServletRequest request) {
        String grantType = request.getParameter(OAuth2ParameterNames.GRANT_TYPE);
        if (grantType == null || !handlers.containsKey(grantType)) {
            return null;
        }
        Authentication clientPrincipal = SecurityContextHolder.getContext().getAuthentication();
        if (clientPrincipal == null) {
            throw invalidRequest("client principal is required");
        }
        return new ChaosGrantAuthenticationToken(
                new AuthorizationGrantType(grantType),
                clientPrincipal,
                requestParameters(request)
        );
    }

    /**
     * 提取请求参数，单值参数保留为字符串，多值参数保留为列表。
     */
    private Map<String, Object> requestParameters(HttpServletRequest request) {
        MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        request.getParameterMap().forEach((key, values) -> {
            for (String value : values) {
                parameters.add(key, value);
            }
        });
        Map<String, Object> result = new LinkedHashMap<>();
        parameters.forEach((key, values) -> result.put(key, values.size() == 1 ? values.get(0) : List.copyOf(values)));
        // 服务端推导的上下文字段不接受客户端同名参数
        result.remove(IP);
        result.remove(USER_AGENT);
        putIfNotBlank(result, IP, clientIp(request));
        putIfNotBlank(result, USER_AGENT, request.getHeader("User-Agent"));
        // 设备号本身由客户端提供：请求头优先，未传请求头时保留表单参数
        putIfNotBlank(result, AuthorizationSessionParameterNames.DEVICE_ID, request.getHeader("X-Device-Id"));
        return result;
    }

    /**
     * 写入非空上下文字段，覆盖同名请求参数。
     */
    private void putIfNotBlank(Map<String, Object> result, String key, String value) {
        if (value != null && !value.isBlank()) {
            result.put(key, value.trim());
        }
    }

    /**
     * 基于可信代理解析客户端 IP；多行 {@code X-Forwarded-For} 按出现顺序合并为一条链路。
     */
    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(
                request.getRemoteAddr(),
                joinHeaders(request.getHeaders("X-Forwarded-For")),
                request.getHeader("X-Real-IP"));
    }

    private static String joinHeaders(Enumeration<String> values) {
        if (values == null) {
            return null;
        }
        List<String> lines = Collections.list(values).stream()
                .filter(value -> value != null && !value.isBlank())
                .toList();
        return lines.isEmpty() ? null : String.join(",", lines);
    }

    /**
     * 创建 OAuth2 invalid_request 异常。
     */
    private OAuth2AuthenticationException invalidRequest(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, description, null));
    }
}
