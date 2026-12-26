package com.chaos.authorization.grant;

import com.chaos.security.api.auth.LoginUser;
import java.util.Map;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

/**
 * 自定义 OAuth2 {@code grant_type} 登录的 SPI。
 *
 * <p>应用注册该类型的 Bean 后，可以扩展社交登录、二维码登录、硬件 token 登录等模式。
 * 处理器负责校验请求参数并返回 {@link LoginUser}；token 创建仍由授权模块统一完成。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ChaosGrantAuthenticationHandler {

    /**
     * 返回当前实现处理的 OAuth2 grant type。
     */
    AuthorizationGrantType grantType();

    /**
     * 认证 token 端点请求。
     *
     * @param parameters 不包含客户端认证信息的 token 请求参数
     * @return 将作为 token principal 的已认证用户
     */
    LoginUser authenticate(Map<String, Object> parameters);

    /**
     * 认证 token 端点请求，需要核对客户端的登录方式覆盖该方法。
     *
     * @param parameters 不包含客户端认证信息的 token 请求参数
     * @param clientId   已通过认证的客户端
     * @return 将作为 token principal 的已认证用户
     * @since 4.4.0
     */
    default LoginUser authenticate(Map<String, Object> parameters, String clientId) {
        return authenticate(parameters);
    }

    /**
     * 这种登录方式是否代表用户开启了一个新会话。
     *
     * <p>默认是。返回 {@code false} 的登录方式（例如用个人访问令牌换访问令牌）签发令牌时不触发互踢，
     * 不会把用户在其他地方的登录踢下线；签发的令牌仍登记到会话索引，按用户强制下线时一并撤销。</p>
     *
     * @return 开启新会话时返回 {@code true}
     * @since 4.4.0
     */
    default boolean createsSession() {
        return true;
    }

    /**
     * 签发的授权由哪个授权派生。来源会话退出、被强制下线或被互踢时，派生的授权一并撤销。
     *
     * <p>在 {@link #authenticate(Map, String)} 成功之后调用。签发后会复查来源是否仍然存在，不存在时撤回并拒绝。
     * 定位派生的授权依赖会话索引。</p>
     *
     * @param parameters 不包含客户端认证信息的 token 请求参数
     * @return 来源授权的 ID；不是派生的授权返回 {@code null}
     * @since 4.4.0
     */
    default String parentAuthorizationId(Map<String, Object> parameters) {
        return null;
    }
}
