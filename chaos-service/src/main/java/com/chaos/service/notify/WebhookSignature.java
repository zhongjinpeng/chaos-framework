package com.chaos.service.notify;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Webhook 签名约定，发送方与接收方共用。
 *
 * <p>{@code X-Timestamp} 为毫秒时间戳，{@code X-Signature = Base64(HMAC-SHA256(secret, timestamp + "\n" + body))}。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public final class WebhookSignature {

    /**
     * 时间戳请求头。
     */
    public static final String TIMESTAMP_HEADER = "X-Timestamp";

    /**
     * 签名请求头。
     */
    public static final String SIGNATURE_HEADER = "X-Signature";

    private WebhookSignature() {
    }

    /**
     * 计算签名。
     *
     * @param secret 端点密钥
     * @param timestamp 毫秒时间戳，与请求头一致
     * @param body 请求体原文
     * @return Base64 编码的 HMAC-SHA256
     */
    public static String sign(String secret, String timestamp, String body) {
        return hmac(secret, timestamp + "\n" + body);
    }

    /**
     * 校验签名与时间戳，供接收方使用。
     *
     * @param secret 端点密钥
     * @param timestamp 请求头中的时间戳，可为 {@code null}
     * @param signature 请求头中的签名，可为 {@code null}
     * @param body 请求体原文，不能是重新序列化后的内容
     * @param tolerance 允许的时间偏差，用于拒绝重放的旧请求
     * @param clock 时钟
     * @return 签名正确且时间在允许范围内时返回 {@code true}
     */
    public static boolean verify(String secret, String timestamp, String signature, String body, Duration tolerance,
            Clock clock) {
        if (timestamp == null || signature == null || body == null) {
            return false;
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp);
        } catch (NumberFormatException ex) {
            return false;
        }
        long now = clock.millis();
        long toleranceMillis = tolerance.toMillis();
        if (sentAt < now - toleranceMillis || sentAt > now + toleranceMillis) {
            return false;
        }
        return MessageDigest.isEqual(
                sign(secret, timestamp, body).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    static String hmac(String secret, String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }
}
