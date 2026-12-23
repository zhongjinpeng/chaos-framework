package com.chaos.service.notify;

import com.chaos.core.context.RequestContext;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 站内实时推送渠道（{@code push}）：对接 {@link PushRelay}（单实例本地转发或多实例 Redis Pub/Sub）向在线连接推送消息。
 *
 * <p>{@link Notification#recipients()} 为接收用户 ID 列表；当接收方填 {@code "*"} 时表示向当前租户下全部在线用户广播。
 * 可通过 {@link Notification#attributes()} 指定：</p>
 * <ul>
 *     <li>{@code tenantId}：目标租户（缺省取当前 {@link RequestContext#tenantId()}）；</li>
 *     <li>{@code event}：SSE 事件名（缺省为 {@code "notification"}）；</li>
 *     <li>{@code eventId} 或 {@code idempotencyKey}：SSE 事件 ID（供断线重连 {@code Last-Event-ID} 识别），
 *     都没有时自动生成；需要补发的消息应传入自己保存的 ID。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public class PushNotificationChannel implements NotificationChannel {

    /**
     * 渠道名。
     */
    public static final String NAME = "push";

    /**
     * 租户广播接收方通配符。
     */
    public static final String BROADCAST_RECIPIENT = "*";

    private final PushRelay pushRelay;

    private final ObjectMapper objectMapper;

    /**
     * 使用默认 {@link ObjectMapper} 创建站内推送渠道。
     *
     * @param pushRelay 实时推送中继
     */
    public PushNotificationChannel(PushRelay pushRelay) {
        this(pushRelay, new ObjectMapper());
    }

    /**
     * 创建站内推送渠道。
     *
     * @param pushRelay 实时推送中继
     * @param objectMapper JSON 序列化器
     */
    public PushNotificationChannel(PushRelay pushRelay, ObjectMapper objectMapper) {
        this.pushRelay = Objects.requireNonNull(pushRelay, "pushRelay must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void send(Notification notification) {
        Objects.requireNonNull(notification, "notification must not be null");
        Map<String, String> attrs = notification.attributes();
        String tenantId = attrs.get("tenantId");
        if (tenantId == null || tenantId.isBlank()) {
            tenantId = RequestContext.tenantId();
        }
        String normalizedTenant = tenantId == null ? "" : tenantId.trim();
        String event = attrs.get("event");
        String normalizedEvent = (event == null || event.isBlank()) ? "notification" : event.trim();
        String eventId = attrs.get("eventId");
        if (eventId == null || eventId.isBlank()) {
            eventId = attrs.get(WebhookNotificationChannel.ATTR_IDEMPOTENCY_KEY);
        }
        if (eventId == null || eventId.isBlank()) {
            // 没有事件 ID 时浏览器重连不会带 Last-Event-ID，断线期间的消息无法定位
            eventId = UUID.randomUUID().toString();
        }
        String data = serializePayload(notification);
        try {
            for (String recipient : notification.recipients()) {
                String targetUserId = BROADCAST_RECIPIENT.equals(recipient) ? null : recipient;
                pushRelay.publish(new PushMessage(eventId, normalizedTenant, targetUserId, normalizedEvent, data));
            }
        } catch (RuntimeException ex) {
            if (ex instanceof NotificationException notificationException) {
                throw notificationException;
            }
            throw new NotificationException("push notification delivery failed: " + ex.getMessage(), ex);
        }
    }

    private String serializePayload(Notification notification) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("subject", notification.subject());
        payload.put("content", notification.content());
        payload.put("attributes", notification.attributes());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JacksonException ex) {
            throw new NotificationException("push payload serialization failed", ex);
        }
    }
}
