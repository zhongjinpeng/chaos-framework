package com.chaos.authorization.oidc;

import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import java.util.Set;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

/**
 * 给 {@code /userinfo} 的返回内容增删 claims 的 SPI。
 *
 * <p>框架默认只返回 {@code sub}、{@code tenantId}，访问令牌带 {@code profile} 范围时再加
 * {@code preferred_username}。姓名、邮箱、手机号等资料由应用注册该类型的 Bean 按授权范围补充。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface OidcUserInfoClaimsCustomizer {

    /**
     * 调整用户信息 claims。
     *
     * @param user 授权对象上的登录用户快照（登录或最近一次刷新时的状态）；主体不是登录用户时为 {@code null}
     * @param authorization 访问令牌所属的授权对象
     * @param scopes 访问令牌的授权范围
     * @param claims 将要返回的 claims，可直接增删；{@code sub} 不应改动
     */
    void customize(LoginUser user, OAuth2Authorization authorization, Set<String> scopes, Map<String, Object> claims);
}
