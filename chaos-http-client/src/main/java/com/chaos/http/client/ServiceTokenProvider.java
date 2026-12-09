package com.chaos.http.client;

/**
 * 服务间调用使用的短期令牌。
 *
 * <p>实现负责缓存与刷新，调用方只在请求头中使用返回的令牌，不记录日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface ServiceTokenProvider {

    /**
     * 获取当前有效令牌；必要时同步刷新。
     *
     * @return 服务访问令牌
     */
    String token();

    /**
     * 丢弃缓存令牌，下一次 {@link #token()} 重新申请。
     */
    void invalidate();

    /**
     * 下游以 401 拒绝某个令牌后调用：仅当缓存仍是该旧令牌时才丢弃，避免并发 401 反复清掉刚刷新的新令牌。
     *
     * <p>默认实现退化为 {@link #invalidate()}；带缓存的实现应覆盖以按令牌比较。</p>
     *
     * @param staleToken 被拒绝请求实际携带的令牌，可为 {@code null}
     */
    default void invalidate(String staleToken) {
        invalidate();
    }
}
