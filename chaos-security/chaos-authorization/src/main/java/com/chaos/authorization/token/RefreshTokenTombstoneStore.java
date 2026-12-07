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
}
