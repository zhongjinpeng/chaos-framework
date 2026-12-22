package com.chaos.audit;

/**
 * 框架内置审计动作编码。
 *
 * <p>动作编码保持稳定，方便 SIEM、日志平台和告警规则按精确值匹配。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class AuditAction {

    /**
     * 登录成功。
     */
    /**
     * 登录相关动作的公共前缀，查询登录日志时使用。
     */
    public static final String AUTH_LOGIN_PREFIX = "auth.login.";

    /**
     * 业务操作日志的动作前缀，{@code @OperationLog} 记录的动作为 {@code operation.<模块>.<操作>}。
     */
    public static final String OPERATION_PREFIX = "operation.";

    public static final String AUTH_LOGIN_SUCCESS = "auth.login.success";

    /**
     * 登录失败。
     */
    public static final String AUTH_LOGIN_FAILURE = "auth.login.failure";

    /**
     * 第一步验证通过，等待第二步验证。
     *
     * @since 4.4.0
     */
    public static final String AUTH_LOGIN_MFA_REQUIRED = "auth.login.mfa_required";

    /**
     * Token 主动撤销。
     */
    public static final String AUTH_TOKEN_REVOKE = "auth.token.revoke";

    /**
     * Refresh token 刷新成功。
     */
    public static final String AUTH_REFRESH_SUCCESS = "auth.refresh.success";

    /**
     * Refresh token 重放嫌疑。
     */
    public static final String AUTH_REFRESH_REPLAY = "auth.refresh.replay";

    /**
     * 登录互踢。
     */
    public static final String AUTH_SESSION_KICKOUT = "auth.session.kickout";

    /**
     * 方法权限拒绝。
     */
    public static final String SECURITY_PERMISSION_DENIED = "security.permission.denied";

    /**
     * 网关认证失败。
     */
    public static final String GATEWAY_AUTH_DENIED = "gateway.auth.denied";

    /**
     * 网关黑名单拒绝。
     */
    public static final String GATEWAY_BLACKLIST_DENIED = "gateway.blacklist.denied";

    /**
     * 网关租户状态拒绝。
     */
    public static final String GATEWAY_TENANT_DENIED = "gateway.tenant.denied";

    private AuditAction() {
    }
}
