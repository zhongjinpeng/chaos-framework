package com.chaos.security.api.access;

/**
 * 通用授权决策服务。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface AuthorizationManager {

    /**
     * 对请求做最终授权决策。
     */
    AuthorizationDecision decide(AuthorizationRequest request);

    /**
     * 判断是否允许访问。
     */
    default boolean isAllowed(AuthorizationRequest request) {
        return decide(request).allowed();
    }
}
