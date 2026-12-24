package com.chaos.web.idempotent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * 默认幂等 key 生成策略。
 *
 * <p>生成格式：{@code idem:{method}:{path}:t={tenantId}:u={userId}:{key}}，开启载荷摘要时追加 {@code :d={sha256}}。</p>
 *
 * <ul>
 *     <li>按租户、用户、方法和路径隔离：避免 A 用户使用的 {@code Idempotency-Key} 挡住 B 用户的请求，
 *     也避免注解上的固定 key 退化为全局锁。</li>
 *     <li>不再使用 traceId 兜底：traceId 每个请求都会重新生成，拼进 key 等于没有幂等保护。
 *     调用方既未提供固定 key 也未提供请求 key 时返回空字符串，由适配层决定拒绝或放行。</li>
 *     <li>载荷摘要段：仅当调用方在 {@link IdempotentKeyContext#payloadDigest()} 中传入摘要时追加。
 *     {@link IdempotentInterceptor} 不再把摘要拼进 key，而是作为指纹单独保存，同 key 不同载荷返回 422。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class DefaultIdempotentKeyGenerator implements IdempotentKeyGenerator {

    /**
     * 生成的 key 前缀，方便在 Redis 中按前缀排查和清理。
     */
    public static final String KEY_PREFIX = "idem:";

    /**
     * 请求边界传入 key 的最大长度，防止超长 key 占用存储。
     */
    public static final int MAX_REQUEST_KEY_LENGTH = 128;

    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private final boolean includePayloadDigest;

    /**
     * 创建默认幂等 key 生成器（当上下文携带非空载荷摘要时追加摘要段，七参默认空摘要时保持原格式不变）。
     */
    public DefaultIdempotentKeyGenerator() {
        this(true);
    }

    /**
     * 创建幂等 key 生成器并显式指定是否允许载荷摘要参与计算。
     *
     * @param includePayloadDigest 为 {@code true} 时若上下文携带非空摘要则追加 {@code :d=...}
     */
    public DefaultIdempotentKeyGenerator(boolean includePayloadDigest) {
        this.includePayloadDigest = includePayloadDigest;
    }

    /**
     * 优先使用固定 key，其次使用请求边界传入的 key；两者都缺失时返回空字符串。
     */
    @Override
    public String generate(IdempotentKeyContext context) {
        String rawKey = !context.fixedKey().isBlank()
                ? context.fixedKey().trim()
                : normalizeRequestKey(context.requestKey());
        if (rawKey.isEmpty()) {
            return "";
        }
        String base = KEY_PREFIX
                + context.method()
                + ":" + context.path()
                + ":t=" + context.tenantId()
                + ":u=" + context.userId()
                + ":" + rawKey;
        if (includePayloadDigest && !context.payloadDigest().isBlank()) {
            return base + ":d=" + normalizeDigest(context.payloadDigest().trim());
        }
        return base;
    }

    /**
     * 计算给定文本的 SHA-256 十六进制摘要。
     *
     * @param content 原始文本
     * @return 64 位小写十六进制摘要
     */
    public static String sha256Hex(String content) {
        return sha256Hex(content == null ? new byte[0] : content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 计算给定字节数组的 SHA-256 十六进制摘要。
     *
     * @param bytes 原始字节
     * @return 64 位小写十六进制摘要
     */
    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm is not available", ex);
        }
    }

    private static String normalizeDigest(String digestOrPayload) {
        if (SHA256_HEX_PATTERN.matcher(digestOrPayload).matches()) {
            return digestOrPayload;
        }
        return sha256Hex(digestOrPayload);
    }

    /**
     * 请求头里的幂等 key 是否合法：去除首尾空白后为 1~128 位可打印 ASCII（0x21~0x7E）。
     *
     * <p>与 WebFlux 的 {@code ReactiveIdempotentWebFilter} 规则相同。空白视为"没有提供"，不算非法。</p>
     *
     * @param requestKey 请求头原值
     * @return 没有提供或格式合法时为 {@code true}
     * @since 4.4.0
     */
    public static boolean isAcceptableRequestKey(String requestKey) {
        return requestKey == null || requestKey.isBlank() || !normalizeRequestKey(requestKey).isEmpty();
    }

    /**
     * 请求 key 来自外部，只接受可打印 ASCII 且限制长度，非法值视为缺失。
     */
    private static String normalizeRequestKey(String requestKey) {
        String trimmed = requestKey == null ? "" : requestKey.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_REQUEST_KEY_LENGTH) {
            return "";
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch < 0x21 || ch > 0x7E) {
                return "";
            }
        }
        return trimmed;
    }
}
