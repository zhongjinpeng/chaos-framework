package com.chaos.service.notify;

import com.chaos.core.constant.ChaosHeaders;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Webhook 渠道（{@code webhook}）：向配置的端点 POST JSON，并用 HMAC-SHA256 签名，接收方据此校验来源。
 *
 * <p>请求体 {@code {"subject","content","attributes","timestamp"}}；请求头 {@code X-Timestamp}（毫秒）与
 * {@code X-Signature = Base64(HMAC-SHA256(secret, timestamp + "\n" + body))}。接收方应校验签名与时间戳窗口。
 * {@link Notification#recipients()} 是端点名，每个端点单独发送，任一失败即抛出异常（已成功的端点不会回滚）。
 * 非 2xx 响应视为失败。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class WebhookNotificationChannel implements NotificationChannel, AutoCloseable {

    /**
     * 渠道名。
     */
    public static final String NAME = "webhook";

    /**
     * 通知扩展属性中用于显式指定幂等键的属性名。
     */
    public static final String ATTR_IDEMPOTENCY_KEY = "idempotencyKey";

    private final Map<String, Endpoint> endpoints;

    private final HttpClient httpClient;

    private final ObjectMapper objectMapper;

    private final Duration timeout;

    private final Clock clock;

    /**
     * 创建 Webhook 渠道。
     *
     * @param endpoints 端点名 → 端点
     * @param objectMapper JSON 序列化
     * @param timeout 连接与读取超时
     * @param clock 时钟
     */
    public WebhookNotificationChannel(Map<String, Endpoint> endpoints, ObjectMapper objectMapper, Duration timeout,
            Clock clock) {
        this.endpoints = Map.copyOf(endpoints);
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public String name() {
        return NAME;
    }

    /**
     * 释放底层 JDK 21 {@link HttpClient} 连接池与 {@code SelectorManager} 平台线程。
     */
    @Override
    public void close() {
        httpClient.close();
    }

    @Override
    public void send(Notification notification) {
        long timestamp = clock.millis();
        String idempotencyKey = resolveIdempotencyKey(notification);
        String body = body(notification, timestamp);
        for (String recipient : notification.recipients()) {
            Endpoint endpoint = endpoints.get(recipient);
            if (endpoint == null) {
                throw new NotificationException("webhook endpoint " + recipient + " is not configured", null);
            }
            post(recipient, endpoint, body, timestamp, idempotencyKey);
        }
    }

    private static String resolveIdempotencyKey(Notification notification) {
        String explicit = notification.attributes().get(ATTR_IDEMPOTENCY_KEY);
        if (explicit == null || explicit.isBlank()) {
            explicit = notification.attributes().get(ChaosHeaders.IDEMPOTENCY_KEY);
        }
        return (explicit == null || explicit.isBlank()) ? UUID.randomUUID().toString() : explicit.trim();
    }

    private void post(String name, Endpoint endpoint, String body, long timestamp, String idempotencyKey) {
        HttpRequest request = HttpRequest.newBuilder(endpoint.url())
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header(ChaosHeaders.IDEMPOTENCY_KEY, idempotencyKey)
                .header("X-Timestamp", String.valueOf(timestamp))
                .header("X-Signature", sign(endpoint.secret(), timestamp + "\n" + body))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2) {
                throw new NotificationException("webhook " + name + " responded " + response.statusCode(), null);
            }
        } catch (IOException ex) {
            throw new NotificationException("webhook " + name + " request failed: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new NotificationException("webhook " + name + " request interrupted", ex);
        }
    }

    private String body(Notification notification, long timestamp) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", notification.subject());
        payload.put("content", notification.content());
        payload.put("attributes", notification.attributes());
        payload.put("timestamp", timestamp);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new NotificationException("webhook payload serialization failed", ex);
        }
    }

    /**
     * 计算签名，接收方可用同一方法校验。
     *
     * @param secret 端点密钥
     * @param content 待签名内容：时间戳 + 换行 + 请求体
     * @return Base64 编码的 HMAC-SHA256
     */
    public static String sign(String secret, String content) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }

    /**
     * Webhook 端点。
     *
     * @param url 地址
     * @param secret 签名密钥
     */
    public record Endpoint(URI url, String secret) {

        /**
         * 校验必填字段。
         */
        public Endpoint {
            Objects.requireNonNull(url, "url must not be null");
            Objects.requireNonNull(secret, "secret must not be null");
        }

        @Override
        public String toString() {
            return "Endpoint[url=" + url + "]";
        }
    }
}
