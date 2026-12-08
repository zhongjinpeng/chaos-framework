package com.chaos.autoconfigure.support;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;

/**
 * 服务令牌配置校验，供 Servlet 与 WebFlux 出站调用装配共用。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class ServiceTokenSettings {

    private ServiceTokenSettings() {
    }

    /**
     * 校验 {@code client-credentials} 模式必填项。
     *
     * @param prefix 配置前缀，用于错误提示
     * @param authServerUrl 授权服务地址
     * @param clientId 客户端标识
     * @param clientSecret 客户端密钥
     * @throws ChaosDiagnosticException 缺少必填项
     */
    public static void requireClientCredentials(
            String prefix, String authServerUrl, String clientId, String clientSecret) {
        if (isBlank(authServerUrl) || isBlank(clientId) || isBlank(clientSecret)) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    prefix + ".mode=client-credentials 配置不完整",
                    "缺少 auth-server-url、client-id 或 client-secret，无法申请服务令牌",
                    "补充 " + prefix + ".auth-server-url、client-id 与 client-secret（密钥通过环境变量注入）"));
        }
    }

    /**
     * 返回授权服务的令牌端点。
     *
     * @param authServerUrl 授权服务地址
     * @return 令牌端点完整地址
     */
    public static String tokenEndpoint(String authServerUrl) {
        return authServerUrl.replaceAll("/+$", "") + "/oauth2/token";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
