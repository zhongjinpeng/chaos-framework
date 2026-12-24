package com.chaos.security.api.signature;

import com.chaos.core.annotation.Beta;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 开放 API 签名算法，服务端校验与客户端 SDK 共用。
 *
 * <p>待签名串（各行以 {@code \n} 连接，末行无换行）：</p>
 * <pre>
 * HTTP 方法（大写）
 * 请求路径（不含查询串，原样，如 /open/orders/detail）
 * 规范化查询串（按参数名、参数值升序，RFC 3986 编码，如 a=1&amp;b=x%20y；无参数为空行）
 * AppKey
 * 时间戳（毫秒）
 * Nonce
 * 请求体 SHA-256 十六进制小写（无请求体时为空串的 SHA-256）
 * </pre>
 * <p>签名为 {@code Base64(HMAC-SHA256(secret, 待签名串))}，放在请求头 {@code X-Signature}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public final class ApiSignatures {

    /**
     * 空请求体的 SHA-256。
     */
    public static final String EMPTY_BODY_SHA256 = sha256Hex(new byte[0]);

    private ApiSignatures() {
    }

    /**
     * 构造待签名串。
     *
     * @param method HTTP 方法
     * @param path 请求路径，不含查询串
     * @param rawQuery 原始（已编码）查询串，可为 {@code null}
     * @param appKey 调用方标识
     * @param timestamp 时间戳（毫秒）
     * @param nonce 随机数
     * @param bodySha256Hex 请求体 SHA-256 十六进制
     * @return 待签名串
     */
    public static String canonicalString(String method, String path, String rawQuery, String appKey,
            String timestamp, String nonce, String bodySha256Hex) {
        return String.join("\n", method.toUpperCase(java.util.Locale.ROOT), path, canonicalQuery(rawQuery), appKey,
                timestamp, nonce, bodySha256Hex);
    }

    /**
     * 计算签名。
     *
     * @param secret 签名密钥
     * @param canonicalString 待签名串
     * @return Base64 编码的 HMAC-SHA256
     */
    public static String sign(String secret, String canonicalString) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(canonicalString.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }

    /**
     * 计算 SHA-256 十六进制小写摘要。
     *
     * @param bytes 内容
     * @return 摘要
     */
    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    /**
     * 规范化查询串：解码后按参数名、参数值排序，再按 RFC 3986 编码。客户端无论怎样编码，结果都一致。
     *
     * @param rawQuery 原始查询串，可为 {@code null}
     * @return 规范化查询串
     */
    public static String canonicalQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return "";
        }
        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String name = separator < 0 ? pair : pair.substring(0, separator);
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            pairs.add(Map.entry(decode(name), decode(value)));
        }
        pairs.sort(Map.Entry.<String, String>comparingByKey().thenComparing(Map.Entry.comparingByValue()));
        List<String> encoded = new ArrayList<>(pairs.size());
        for (Map.Entry<String, String> pair : pairs) {
            encoded.add(encode(pair.getKey()) + "=" + encode(pair.getValue()));
        }
        return String.join("&", encoded);
    }

    /**
     * 查询串是否能按 {@code application/x-www-form-urlencoded} 解码。
     *
     * <p>{@code %zz} 这类非法转义会让 {@link #canonicalQuery(String)} 抛 {@link IllegalArgumentException}。
     * 调用方应在验签前先判断：畸形查询串属于请求本身无效（401），不是校验服务不可用（503）。</p>
     *
     * @param rawQuery 原始查询串，可为空
     * @return 可以解码时返回 {@code true}
     * @since 4.4.0
     */
    public static boolean isWellFormedQuery(String rawQuery) {
        try {
            canonicalQuery(rawQuery);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~");
    }
}
