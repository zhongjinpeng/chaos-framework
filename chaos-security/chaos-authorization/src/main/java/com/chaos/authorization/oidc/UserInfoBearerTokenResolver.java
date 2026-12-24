package com.chaos.authorization.oidc;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;

/**
 * 只在 {@code /userinfo} 端点上读取 Bearer 令牌。
 *
 * <p>授权服务器过滤器链上的其他端点（令牌、内省、撤销等）用客户端凭据认证，不应因为请求里带了
 * {@code Authorization: Bearer} 而改变行为。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class UserInfoBearerTokenResolver implements BearerTokenResolver {

    private final BearerTokenResolver delegate = new DefaultBearerTokenResolver();

    private final String userInfoEndpoint;

    /**
     * 创建解析器。
     *
     * @param userInfoEndpoint 用户信息端点路径，如 {@code /userinfo}
     */
    public UserInfoBearerTokenResolver(String userInfoEndpoint) {
        this.userInfoEndpoint = Objects.requireNonNull(userInfoEndpoint, "userInfoEndpoint must not be null");
    }

    @Override
    public String resolve(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return userInfoEndpoint.equals(path) ? delegate.resolve(request) : null;
    }
}
