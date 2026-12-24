package com.chaos.authorization.grant;

import com.chaos.authorization.ratelimit.ServletClientIps;
import com.chaos.authorization.session.AuthorizationSessionParameterNames;
import com.chaos.core.net.ForwardedClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationCodeAuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationConverter;

/**
 * 授权码换令牌请求的转换器：在标准转换结果上补充登录上下文。
 *
 * <p>参数校验沿用 Spring Authorization Server 的实现。{@code ip}、{@code user_agent} 由服务端推导并覆盖客户端同名参数，
 * 设备号取 {@code X-Device-Id} 请求头，未传请求头时保留表单参数，与自定义 grant_type 的处理一致。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class ChaosAuthorizationCodeAuthenticationConverter implements AuthenticationConverter {

    static final String IP = "ip";

    static final String USER_AGENT = "user_agent";

    private final AuthenticationConverter delegate = new OAuth2AuthorizationCodeAuthenticationConverter();

    private final ForwardedClientIpResolver clientIpResolver;

    /**
     * 创建转换器。
     *
     * @param clientIpResolver 基于可信代理的客户端 IP 解析器
     */
    public ChaosAuthorizationCodeAuthenticationConverter(ForwardedClientIpResolver clientIpResolver) {
        this.clientIpResolver = Objects.requireNonNull(clientIpResolver, "clientIpResolver must not be null");
    }

    /**
     * 转换授权码换令牌请求；不是 {@code authorization_code} 请求时返回 {@code null}。
     */
    @Override
    public Authentication convert(HttpServletRequest request) {
        Authentication converted = delegate.convert(request);
        if (!(converted instanceof OAuth2AuthorizationCodeAuthenticationToken codeAuthentication)) {
            return converted;
        }
        Map<String, Object> parameters = new LinkedHashMap<>(codeAuthentication.getAdditionalParameters());
        // 服务端推导的上下文字段不接受客户端同名参数
        parameters.remove(IP);
        parameters.remove(USER_AGENT);
        putIfNotBlank(parameters, IP, ServletClientIps.resolve(clientIpResolver, request));
        putIfNotBlank(parameters, USER_AGENT, request.getHeader("User-Agent"));
        putIfNotBlank(parameters, AuthorizationSessionParameterNames.DEVICE_ID, request.getHeader("X-Device-Id"));
        return new OAuth2AuthorizationCodeAuthenticationToken(
                codeAuthentication.getCode(),
                (Authentication) codeAuthentication.getPrincipal(),
                codeAuthentication.getRedirectUri(),
                parameters);
    }

    private static void putIfNotBlank(Map<String, Object> parameters, String key, String value) {
        if (value != null && !value.isBlank()) {
            parameters.put(key, value.trim());
        }
    }
}
