package com.chaos.authorization.token;

import java.io.Serializable;

/**
 * 已轮换 refresh token 的重放检测墓碑摘要。
 *
 * @param authorizationId 所属授权家族 ID
 * @param tenantId 租户 ID，可为空字符串
 * @param principalName 用户主体标识
 * @param clientId OAuth2 客户端 ID
 * @author Michael
 * @since 1.0.0
 */
public record RefreshTokenTombstone(
        String authorizationId,
        String tenantId,
        String principalName,
        String clientId
) implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 规范化各字符串字段为空安全文本。
     */
    public RefreshTokenTombstone {
        authorizationId = authorizationId == null ? "" : authorizationId.trim();
        tenantId = tenantId == null ? "" : tenantId.trim();
        principalName = principalName == null ? "" : principalName.trim();
        clientId = clientId == null ? "" : clientId.trim();
    }

    /**
     * 兼容不带租户 ID 的三参构造器。
     */
    public RefreshTokenTombstone(String authorizationId, String principalName, String clientId) {
        this(authorizationId, "", principalName, clientId);
    }
}
