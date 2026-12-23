package com.chaos.service.notify;

import com.chaos.core.constant.ChaosHeaders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * 发送带签名的 JSON Webhook，请求体由调用方决定。签名约定见 {@link WebhookSignature}。
 *
 * <p>不跟随重定向：重定向目标不在配置的端点内。非 2xx 响应视为失败。线程安全。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
public class SignedWebhookClient implements AutoCloseable {

    private final HttpClient httpClient;

    private final Duration timeout;

    private final Clock clock;

    /**
     * 创建客户端。
     *
     * @param timeout 连接与读取超时
     * @param clock 时钟
     */
    public SignedWebhookClient(Duration timeout, Clock clock) {
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * 使用当前时间签名并发送。
     *
     * @param name 端点名，只用于错误信息
     * @param url 地址
     * @param secret 签名密钥
     * @param body JSON 请求体
     * @param idempotencyKey 幂等键，重试时保持不变
     * @throws NotificationException 发送失败
     */
    public void post(String name, URI url, String secret, String body, String idempotencyKey) {
        post(name, url, secret, body, idempotencyKey, clock.millis(), Map.of());
    }

    /**
     * 使用指定时间戳签名并发送。
     *
     * @param name 端点名，只用于错误信息
     * @param url 地址
     * @param secret 签名密钥
     * @param body JSON 请求体
     * @param idempotencyKey 幂等键，重试时保持不变
     * @param timestamp 毫秒时间戳
     * @param extraHeaders 附加请求头，例如迁移期间同时携带旧签名
     * @throws NotificationException 发送失败
     */
    public void post(String name, URI url, String secret, String body, String idempotencyKey, long timestamp,
            Map<String, String> extraHeaders) {
        String sentAt = String.valueOf(timestamp);
        HttpRequest.Builder request = HttpRequest.newBuilder(url)
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        extraHeaders.forEach(request::setHeader);
        request.setHeader("Content-Type", "application/json")
                .setHeader(ChaosHeaders.IDEMPOTENCY_KEY, idempotencyKey)
                .setHeader(WebhookSignature.TIMESTAMP_HEADER, sentAt)
                .setHeader(WebhookSignature.SIGNATURE_HEADER, WebhookSignature.sign(secret, sentAt, body));
        try {
            int status = httpClient.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status / 100 != 2) {
                throw new NotificationException("webhook " + name + " responded " + status, null);
            }
        } catch (IOException ex) {
            throw new NotificationException("webhook " + name + " request failed: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new NotificationException("webhook " + name + " request interrupted", ex);
        }
    }

    /**
     * 释放底层 {@link HttpClient} 的连接池与线程。
     */
    @Override
    public void close() {
        httpClient.close();
    }
}
