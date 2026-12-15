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

    /**
     * 决策是否只做内存计算、不会阻塞调用线程。
     *
     * <p>响应式调用方（如网关）据此决定是否把 {@link #decide} 切换到弹性线程池。默认 {@code false}：
     * 自定义实现可能访问 Redis、数据库或远程服务。{@link AuthorizationManagerBuilder} 只在没有动态策略来源、
     * 也没有自定义策略时构造出返回 {@code true} 的实例。</p>
     *
     * @return 决策不阻塞时返回 {@code true}
     * @since 2.0.1
     */
    default boolean nonBlocking() {
        return false;
    }
}
