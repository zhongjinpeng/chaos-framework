package com.chaos.security.api.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

/**
 * JWT token 标识工具。
 *
 * <p>授权服务器（写黑名单）、资源服务器和网关（读黑名单）必须使用完全相同的标识规则，否则撤销对另一侧不可见。
 * 规则：优先使用 jti；没有 jti 时使用原始 token value 的 SHA-256 摘要，避免在 Redis 中保存 token 明文。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class JwtTokenIds {

    /**
     * token 没有过期时间时的黑名单保留时长。
     */
    public static final Duration DEFAULT_REVOCATION_TTL = Duration.ofHours(2);

    /**
     * JWT / token introspection 响应中的 token 唯一标识 claim 名。
     */
    public static final String JTI_CLAIM = "jti";

    private JwtTokenIds() {
    }

    /**
     * 按 jti 优先、token 摘要兜底的规则生成 token 标识。
     *
     * @param jti JWT 的 jti claim，可为空
     * @param tokenValue 原始 token 字符串
     * @return token 标识
     */
    public static String resolve(String jti, String tokenValue) {
        if (jti != null && !jti.isBlank()) {
            return jti;
        }
        return fromTokenValue(tokenValue);
    }

    /**
     * 按 claim 集合（JWT claims 或 opaque token 内省属性）中的 {@code jti} 优先、token 摘要兜底生成 token 标识。
     *
     * <p>资源服务器、响应式资源服务器与网关检查 opaque token 撤销状态时统一使用该方法，
     * 与授权服务器撤销时写入黑名单的标识保持一致。</p>
     *
     * @param claims claim 集合，可为 {@code null}
     * @param tokenValue 原始 token 字符串
     * @return token 标识
     */
    public static String resolveFromClaims(Map<String, ?> claims, String tokenValue) {
        Object jti = claims == null ? null : claims.get(JTI_CLAIM);
        return resolve(jti == null ? null : jti.toString(), tokenValue);
    }

    /**
     * 根据原始 token value 生成稳定 token 标识。
     */
    public static String fromTokenValue(String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            throw new IllegalArgumentException("tokenValue must not be blank");
        }
        return sha256(tokenValue);
    }

    /**
     * 黑名单保留时长在 token 过期时间之上追加的时钟偏差余量。
     *
     * <p>网关和资源服务器接受到 {@code exp + clockSkew}（默认 60 秒）。黑名单条目若恰好在 {@code exp} 消失，
     * 被踢下线或已登出的 token 在过期后的偏差窗口内又能通过校验。余量取 2 分钟，覆盖默认偏差并留有余地；
     * 资源服务器把 {@code clock-skew} 调到 2 分钟以上时不在保护范围内。</p>
     *
     * @since 4.4.0
     */
    public static final Duration REVOCATION_CLOCK_SKEW_ALLOWANCE = Duration.ofMinutes(2);

    /**
     * 按 token 过期时间计算黑名单保留时长：{@code exp - now} 加上 {@link #REVOCATION_CLOCK_SKEW_ALLOWANCE}。
     *
     * @param expiresAt token 过期时间，可为空
     * @param now 当前时间
     * @return 过期时间为空时返回 {@link #DEFAULT_REVOCATION_TTL}；过期已超过余量时返回负数或零，由实现兜底
     */
    public static Duration revocationTtl(Instant expiresAt, Instant now) {
        return expiresAt == null
                ? DEFAULT_REVOCATION_TTL
                : Duration.between(now, expiresAt).plus(REVOCATION_CLOCK_SKEW_ALLOWANCE);
    }

    private static String sha256(String tokenValue) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(tokenValue.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }
    }
}
