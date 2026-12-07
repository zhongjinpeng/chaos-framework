package com.chaos.authorization.grant;

import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditAttributes;
import com.chaos.authorization.session.AuthorizationLoginContext;
import java.util.Map;

/**
 * 登录审计安全属性提取器。
 *
 * <p>只提取登录日志查询所需的非敏感字段，严禁把 password、token、验证码或客户端密钥
 * 写入审计事件。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class LoginAuditAttributes {

    private static final String[] TENANT_KEYS = {"tenant_id", "tenantId", "tenant_code", "tenantCode"};

    private LoginAuditAttributes() {
    }

    static Map<String, String> from(
            Map<String, Object> parameters,
            AuthorizationLoginContext loginContext) {
        return from(stringValue(parameters, AuditAttributeKeys.USERNAME), loginContext);
    }

    static Map<String, String> from(String username, AuthorizationLoginContext loginContext) {
        return AuditAttributes.create()
                .putIfNotBlank(AuditAttributeKeys.USERNAME, username)
                .putIfNotBlank(AuditAttributeKeys.GRANT_TYPE, loginContext.grantType())
                .putIfNotBlank(AuditAttributeKeys.DEVICE_ID, loginContext.deviceId())
                .putIfNotBlank(AuditAttributeKeys.USER_AGENT, loginContext.userAgent())
                .build();
    }

    static String tenant(Map<String, Object> parameters) {
        for (String key : TENANT_KEYS) {
            String value = stringValue(parameters, key);
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String stringValue(Map<String, Object> parameters, String key) {
        if (parameters == null) {
            return "";
        }
        Object value = parameters.get(key);
        return value instanceof String text ? text.trim() : "";
    }

}
