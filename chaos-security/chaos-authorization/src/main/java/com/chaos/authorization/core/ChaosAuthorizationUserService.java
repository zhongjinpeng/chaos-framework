package com.chaos.authorization.core;

import com.chaos.authorization.external.ExternalIdentity;
import com.chaos.security.api.auth.LoginUser;
import java.util.Optional;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 连接授权服务器与业务身份存储的扩展点。
 *
 * <p>启用 {@code chaos-authorization-starter} 的应用应提供该类型的 Bean。
 * 框架负责 OAuth2 token 签发；业务应用负责用户凭证校验、租户解析和权限加载。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ChaosAuthorizationUserService {

    /**
     * 认证用户名密码登录请求。
     *
     * @param username 用户提交的用户名
     * @param password 用户提交的明文密码；实现方必须按自身密码策略完成校验
     * @return 包含租户、角色和权限信息的已认证用户
     */
    LoginUser authenticateByUsername(String username, String password);

    /**
     * 认证带租户标识的用户名密码登录请求。
     *
     * <p>租户标识由客户端通过 {@code tenant_id}(优先)或 {@code tenant_code} 参数提交,
     * 具体语义由实现方解释(租户 ID 或租户编码)。未覆盖该方法时忽略租户标识。</p>
     *
     * @param tenant 用户提交的租户标识(租户 ID 或租户编码)
     * @param username 用户提交的用户名
     * @param password 用户提交的明文密码；实现方必须按自身密码策略完成校验
     * @return 包含租户、角色和权限信息的已认证用户
     */
    default LoginUser authenticateByUsername(String tenant, String username, String password) {
        return authenticateByUsername(username, password);
    }

    /**
     * 在短信验证码通过校验后加载用户。
     *
     * @param mobile 用户提交的手机号
     * @return 包含租户、角色和权限信息的已认证用户
     */
    LoginUser loadByMobile(String mobile);

    /**
     * 在短信验证码通过校验后按租户标识与手机号加载用户。
     *
     * <p>默认不区分租户，直接委托 {@link #loadByMobile(String)}。</p>
     *
     * @param tenant 用户提交的租户标识（{@code tenant_id} 或 {@code tenant_code}），未传时为空字符串
     * @param mobile 用户提交的手机号
     * @return 包含租户、角色和权限信息的已认证用户
     */
    default LoginUser loadByMobile(String tenant, String mobile) {
        return loadByMobile(mobile);
    }

    /**
     * 邮箱验证码核验通过后，按租户和邮箱加载登录用户（{@code grant_type=email_code}）。
     *
     * <p>默认不支持；有客户端在 grant-types 中声明 {@code email_code} 时必须覆盖，否则启动失败。
     * 用户不存在或不可用时抛出 {@link org.springframework.security.core.AuthenticationException} 的子类。</p>
     *
     * @param tenant 租户标识，可为空字符串
     * @param email 规范化后的邮箱（小写、去除首尾空格）
     * @return 登录用户
     * @since 4.3.0
     */
    default LoginUser loadByEmail(String tenant, String email) {
        throw new AuthenticationServiceException(
                "ChaosAuthorizationUserService does not support email login; override loadByEmail");
    }

    /**
     * 按外部身份（LDAP、企业微信、钉钉等）加载用户，身份已由身份源确认。
     *
     * <p>应按“租户 + 身份源名称 + {@link ExternalIdentity#subject()}”查找绑定关系。手机号、邮箱、用户名可能被重新分配，
     * 不要用它们自动关联已有账号。没有绑定或账号不可用时抛出
     * {@link org.springframework.security.core.AuthenticationException} 的子类。</p>
     *
     * @param tenant   租户标识，可为空字符串
     * @param identity 外部身份
     * @return 登录用户
     * @since 4.4.0
     */
    default LoginUser loadByExternalIdentity(String tenant, ExternalIdentity identity) {
        throw new AuthenticationServiceException(
                "ChaosAuthorizationUserService does not support external login; override loadByExternalIdentity");
    }

    /**
     * 在 {@code refresh_token} 刷新令牌时按租户与用户 ID 重新加载最新用户状态与权限。
     *
     * <p>返回非空 {@link LoginUser} 时，新签发的访问令牌将写入最新的角色、权限与租户信息；
     * 若账号已被封禁、注销或冻结，实现方应直接抛出 {@code org.springframework.security.core.AuthenticationException}
     * （如 {@code DisabledException}、{@code LockedException}）以拒绝刷新。默认返回 {@link Optional#empty()}，
     * 表示沿用首次登录时的主体快照。</p>
     *
     * @param tenantId 首次登录或当前授权绑定的租户 ID，可为空字符串
     * @param userId 用户主体 ID
     * @return 最新登录用户快照；为空时沿用原授权中的主体信息
     */
    default Optional<LoginUser> loadByUserId(String tenantId, String userId) {
        return Optional.empty();
    }

    /**
     * 刷新令牌时重新加载用户，并提供正在刷新的授权对象。
     *
     * <p>需要按会话做判断（例如会话最长时长）的实现覆盖本方法：会话起始时间用
     * {@link com.chaos.authorization.session.AuthorizationSessionAttributes#sessionStartedAt(OAuth2Authorization)}
     * 读取，登录方式、设备、IP 用
     * {@link com.chaos.authorization.session.AuthorizationLoginContext#fromAttributes(java.util.Map)} 读取。
     * 要拒绝刷新时抛出 {@code AuthenticationException}。默认委托 {@link #loadByUserId(String, String)}。</p>
     *
     * @param tenantId 当前授权绑定的租户 ID，可为空字符串
     * @param userId 用户主体 ID
     * @param authorization 正在刷新的授权对象（刷新前的状态）
     * @return 最新登录用户快照；为空时沿用原授权中的主体信息
     * @since 4.4.0
     */
    default Optional<LoginUser> loadByUserId(String tenantId, String userId, OAuth2Authorization authorization) {
        return loadByUserId(tenantId, userId);
    }
}
