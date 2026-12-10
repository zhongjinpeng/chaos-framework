package com.chaos.gateway.filter;

/**
 * 解析 {@code Authorization: Bearer <token>} 请求头。
 *
 * <p>认证方案名按 RFC 7235 不区分大小写，与资源服务器的 {@code DefaultBearerTokenResolver} 保持一致：
 * 否则同一个 {@code bearer xxx} 在网关返回 401、直连服务却能通过。</p>
 *
 * @author Michael
 * @since 2.0.1
 */
final class BearerTokens {

    private static final String PREFIX = "Bearer ";

    private BearerTokens() {
    }

    /**
     * 返回 token；请求头缺失、方案不是 Bearer 或 token 为空时返回 {@code null}。
     */
    static String resolve(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return null;
        }
        String token = authorization.substring(PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }
}
