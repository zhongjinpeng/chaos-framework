package com.chaos.authorization.mfa;

import java.time.Duration;
import java.util.Optional;

/**
 * 两步验证的短期状态。集群部署必须使用共享存储。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface MfaChallengeStore {

    /**
     * 保存，{@code ttl} 后自动失效。
     */
    void save(MfaChallenge challenge, Duration ttl);

    /**
     * 占用一次尝试机会并返回登录；不存在、已过期或尝试次数用完时为空。计数必须是原子的。
     */
    Optional<MfaChallenge> attempt(String id, int maxAttempts);

    /**
     * 原子删除，并发提交时只有一个调用方得到 {@code true}。
     */
    boolean remove(String id);

    /**
     * 原子占用一个只能使用一次的标识。
     *
     * @return 首次占用返回 {@code true}
     */
    boolean claimOnce(String key, Duration ttl);
}
