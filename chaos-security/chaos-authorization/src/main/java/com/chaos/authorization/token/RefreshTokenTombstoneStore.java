package com.chaos.authorization.token;

import java.time.Duration;

/**
 * 已轮换 refresh token 重放检测墓碑存储端口。
 *
 * <p>当 {@code reuse-refresh-tokens=false} 时，每次刷新都会使旧 refresh token 失效并签发新令牌。
 * 若旧 refresh token 随后再次被提交（重放攻击或客户端令牌泄露），通过消费墓碑即可跨节点定位当前授权家族，
 * 立即撤销整个授权会话并拉黑活跃访问令牌。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface RefreshTokenTombstoneStore {

    /**
     * 记录已轮换的旧 refresh token 哈希墓碑。
     *
     * @param tokenHash 旧 refresh token 的 SHA-256 十六进制摘要
     * @param tombstone 授权家族摘要
     * @param ttl 保留有效期
     */
    void put(String tokenHash, RefreshTokenTombstone tombstone, Duration ttl);

    /**
     * 原子读取并移除指定 refresh token 哈希对应的墓碑。
     *
     * @param tokenHash 提交的 refresh token SHA-256 十六进制摘要
     * @return 命中且未过期时返回墓碑摘要，否则返回 {@code null}
     */
    RefreshTokenTombstone consume(String tokenHash);

    /**
     * 原子占用一次 refresh token 的刷新名额，用于在轮换模式下拒绝同一 refresh token 的并发刷新。
     *
     * <p>授权记录的读取与写回不是原子操作：两个请求（可能在不同实例上）同时提交同一 refresh token 时都能通过校验、
     * 各自拿到新令牌，墓碑检测也不会触发。占用失败的请求按重放拒绝。默认实现总是返回 {@code true}（不做并发保护），
     * 内置内存与 Redis 实现均已覆盖。</p>
     *
     * @param tokenHash 提交的 refresh token SHA-256 十六进制摘要
     * @param ttl 占用保留时长
     * @return 首次占用返回 {@code true}，已被占用返回 {@code false}
     */
    default boolean tryClaim(String tokenHash, Duration ttl) {
        return true;
    }

    /**
     * 释放 {@link #tryClaim(String, Duration)} 的占用（刷新失败时调用，允许客户端立即重试）。
     *
     * @param tokenHash refresh token 哈希
     */
    default void releaseClaim(String tokenHash) {
    }
}
