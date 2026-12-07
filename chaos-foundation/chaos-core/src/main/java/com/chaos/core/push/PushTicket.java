package com.chaos.core.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.ContextIdentifiers;
import java.time.Instant;
import java.util.Objects;

/**
 * 浏览器 {@code EventSource} 建立 SSE 长连接时使用的一次性短期票据。
 *
 * <p>原生 {@code EventSource} 不支持自定义 {@code Authorization} 请求头；客户端先通过带 Bearer 令牌的普通请求换取短期一次性票据，
 * 再以 {@code /api/push/connect?ticket=...} 建立连接，避免长期访问令牌出现在 URL 日志或 Cookie 中。</p>
 *
 * @param ticket 随机一次性票据标识
 * @param tenantId 已认证租户标识
 * @param userId 已认证用户标识
 * @param expiresAt 票据过期时间
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record PushTicket(String ticket, String tenantId, String userId, Instant expiresAt) {

    /**
     * 规范化并校验票据字段。
     */
    public PushTicket {
        if (ticket == null || ticket.isBlank()) {
            throw new IllegalArgumentException("ticket must not be blank");
        }
        tenantId = ContextIdentifiers.sanitizeIdentifier("tenantId", tenantId);
        userId = ContextIdentifiers.sanitizeIdentifier("userId", userId);
        if (userId.isEmpty()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    /**
     * 判断票据在给定时间点是否已过期。
     *
     * @param now 当前参考时间
     * @return 已过期时返回 {@code true}
     */
    public boolean isExpired(Instant now) {
        return !expiresAt.isAfter(Objects.requireNonNull(now, "now must not be null"));
    }
}
