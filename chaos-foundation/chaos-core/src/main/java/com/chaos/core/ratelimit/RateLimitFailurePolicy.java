package com.chaos.core.ratelimit;

/**
 * 限流存储（如 Redis）不可用时，单个接口的处理策略。
 *
 * <p>全局默认由 {@code chaos.web.rate-limit.fail-open} 决定（4.4.0 起默认拒绝）。两类接口需要各自表态：
 * 登录、发验证码、支付这类防刷接口必须 {@link #REJECT}，否则打挂 Redis 就等于关掉限流；
 * 只读查询、健康探测这类接口可以 {@link #ALLOW}，避免限流存储故障放大成全站不可用。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public enum RateLimitFailurePolicy {

    /**
     * 跟随全局配置。
     */
    DEFAULT,

    /**
     * 限流存储不可用时放行。
     */
    ALLOW,

    /**
     * 限流存储不可用时拒绝（返回 429）。
     */
    REJECT;

    /**
     * 结合全局默认值得出是否放行。
     *
     * @param globalFailOpen 全局是否降级放行
     * @return 放行时返回 {@code true}
     */
    public boolean failOpen(boolean globalFailOpen) {
        return switch (this) {
            case ALLOW -> true;
            case REJECT -> false;
            case DEFAULT -> globalFailOpen;
        };
    }
}
