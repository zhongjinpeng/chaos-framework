package com.chaos.authorization.password;

/**
 * 登录失败次数限制端口。
 *
 * <p>用于在 token 端点防御暴力破解和撞库：连续失败达到阈值后在锁定期内直接拒绝，
 * 不再调用业务身份服务校验密码。实现必须是线程安全的，集群部署应使用共享存储（如 Redis）。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface LoginFailureLimiter {

    /**
     * 判断登录主体当前是否处于锁定状态。
     *
     * @param key 登录主体标识（通常为租户 + 用户名）
     * @return 已锁定时返回 {@code true}
     */
    boolean isLocked(String key);

    /**
     * 记录一次认证失败。
     *
     * @param key 登录主体标识
     */
    void recordFailure(String key);

    /**
     * 原子地占用一次尝试名额：未达到阈值时计数加一并返回 {@code true}，已达到阈值返回 {@code false}。
     *
     * <p>调用方应在校验凭据<b>之前</b>调用，凭据错误时名额保留（即计为一次失败），成功时调用 {@link #reset}，
     * 基础设施故障时调用 {@link #releaseAttempt} 退还。这样并发请求无法同时越过阈值。</p>
     *
     * <p>默认实现由 {@link #isLocked} 与 {@link #recordFailure} 组合而成，<b>不是原子的</b>；
     * 内置实现均已覆盖，自定义实现应同样覆盖。</p>
     *
     * @param key 登录主体标识
     * @return 获得名额时返回 {@code true}
     */
    default boolean tryAcquireAttempt(String key) {
        if (isLocked(key)) {
            return false;
        }
        recordFailure(key);
        return true;
    }

    /**
     * 退还 {@link #tryAcquireAttempt} 占用的名额，用于认证因基础设施故障（而非凭据错误）失败的情况。
     *
     * <p>默认实现不做任何事，即故障也计为一次失败。</p>
     *
     * @param key 登录主体标识
     */
    default void releaseAttempt(String key) {
    }

    /**
     * 认证成功后清除失败计数。
     *
     * @param key 登录主体标识
     */
    void reset(String key);
}
