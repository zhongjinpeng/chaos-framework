package com.chaos.authorization.kickout;

import com.chaos.authorization.session.AuthorizationLoginContext;
import com.chaos.security.api.auth.LoginUser;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 登录互踢服务。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface AuthorizationKickoutService {

    /**
     * 对一次成功登录应用已配置的互踢策略。
     *
     * @param user 已认证用户
     * @param registeredClient token 请求使用的 OAuth2 客户端
     */
    default void kickout(LoginUser user, RegisteredClient registeredClient) {
        kickout(user, registeredClient, AuthorizationLoginContext.empty());
    }

    /**
     * 对一次成功登录应用已配置的互踢策略。
     *
     * @param user 已认证用户
     * @param registeredClient token 请求使用的 OAuth2 客户端
     * @param loginContext 登录上下文
     */
    void kickout(LoginUser user, RegisteredClient registeredClient, AuthorizationLoginContext loginContext);

    /**
     * 新授权保存成功后应用互踢策略，保留刚签发的授权。
     *
     * <p>{@code ChaosGrantAuthenticationProvider} 在 token 生成并保存成功后才调用本方法，避免签发失败时用户
     * 旧会话已被踢掉。默认委托 {@link #kickout(LoginUser, RegisteredClient, AuthorizationLoginContext)}；
     * 通过授权存储或会话索引查找旧会话的自定义实现应覆盖本方法，跳过 {@code retainedAuthorizationId}，
     * 并且只撤销签发早于它的授权（见 {@link AuthorizationRecency}）：同一用户并发登录时两次登录都会先保存再互踢，
     * 只跳过自己会让两者互相撤销。</p>
     *
     * @param user 已认证用户
     * @param registeredClient token 请求使用的 OAuth2 客户端
     * @param loginContext 登录上下文
     * @param retainedAuthorizationId 刚保存、不能被踢掉的新授权 ID，可为 {@code null}
     * @since 1.0.0
     */
    default void kickout(
            LoginUser user,
            RegisteredClient registeredClient,
            AuthorizationLoginContext loginContext,
            String retainedAuthorizationId) {
        kickout(user, registeredClient, loginContext);
    }

    /**
     * 记录新签发授权。
     *
     * <p>默认不处理，只有需要维护会话索引的实现才覆盖该方法。</p>
     *
     * @param user 已认证用户
     * @param registeredClient token 请求使用的 OAuth2 客户端
     * @param authorization 新保存的授权对象
     */
    default void record(
            LoginUser user,
            RegisteredClient registeredClient,
            OAuth2Authorization authorization,
            AuthorizationLoginContext loginContext) {
    }
}
