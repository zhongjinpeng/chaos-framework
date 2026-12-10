package com.chaos.security.token;

/**
 * 访问令牌撤销黑名单检查策略，对应 {@code chaos.security.token.jwt.revocation-check-enabled} 与
 * {@code chaos.security.token.jwt.revocation-fail-open}。
 *
 * @param checkEnabled 是否检查撤销黑名单
 * @param failOpen 撤销服务异常时是否放行；{@code false} 时返回 503
 * @author Michael
 * @since 2.0.0
 */
public record TokenRevocationPolicy(boolean checkEnabled, boolean failOpen) {

    /**
     * 默认策略：检查黑名单，撤销服务异常时拒绝请求（fail-closed）。
     *
     * @return 默认策略
     */
    public static TokenRevocationPolicy defaults() {
        return new TokenRevocationPolicy(true, false);
    }
}
