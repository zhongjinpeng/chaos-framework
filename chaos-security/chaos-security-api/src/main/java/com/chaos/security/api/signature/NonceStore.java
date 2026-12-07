package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.time.Duration;

/**
 * 记录已使用的 nonce，防止同一请求被重放。
 *
 * <p>多实例部署必须使用共享存储（{@code chaos-security-redis} 的 {@code RedisNonceStore}），
 * 否则请求被转发到另一个实例时可以重放。{@link InMemoryNonceStore} 只用于开发和测试。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface NonceStore {

    /**
     * 原子地记录 nonce。
     *
     * @param appKey 调用方标识
     * @param nonce 随机数
     * @param ttl 记录保留时长，应不小于签名时间窗口的两倍
     * @return 首次出现返回 {@code true}；已存在（重放）返回 {@code false}
     */
    boolean markIfAbsent(String appKey, String nonce, Duration ttl);
}
