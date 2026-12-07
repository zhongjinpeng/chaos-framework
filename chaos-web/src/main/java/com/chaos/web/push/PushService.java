package com.chaos.web.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;

/**
 * 业务代码使用的推送入口：把对象序列化为 JSON 后推送给指定用户或指定租户下的全部在线用户。
 *
 * <p>请求线程内可直接调用无 {@code tenantId} 参数的方法（自动从 {@link RequestContext} 提取当前租户）；
 * 无请求上下文的后台定时任务、异步线程可调用显式传入 {@code tenantId} 的重载方法。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class PushService {

    private final PushRelay pushRelay;

    private final ObjectMapper objectMapper;

    /**
     * 创建推送服务。
     *
     * @param pushRelay 推送转发
     * @param objectMapper JSON 序列化
     */
    public PushService(PushRelay pushRelay, ObjectMapper objectMapper) {
        this.pushRelay = Objects.requireNonNull(pushRelay, "pushRelay must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    /**
     * 推送给当前租户下的指定用户（该用户所有在线连接）。
     *
     * @param userId 用户 ID
     * @param event 事件名
     * @param payload 消息内容
     */
    public void pushToUser(String userId, String event, Object payload) {
        pushToUser(RequestContext.tenantId(), userId, event, payload);
    }

    /**
     * 推送给显式指定租户下的指定用户（适用于无 {@link RequestContext} 的后台任务）。
     *
     * @param tenantId 租户标识（平台级用户可传空字符串，不能为 {@code null}）
     * @param userId 用户 ID
     * @param event 事件名
     * @param data 消息内容
     */
    public void pushToUser(String tenantId, String userId, String event, Object data) {
        pushToUserWithId(null, tenantId, userId, event, data);
    }

    /**
     * 推送带事件 ID 的消息给指定租户下的指定用户，支持客户端断线重连 {@code Last-Event-ID} 对齐。
     *
     * @param id 事件唯一标识，可为 {@code null}
     * @param tenantId 租户标识
     * @param userId 用户 ID
     * @param event 事件名
     * @param data 消息内容
     */
    public void pushToUserWithId(String id, String tenantId, String userId, String event, Object data) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        pushRelay.publish(new PushMessage(id, tenantId, userId, event, json(data)));
    }

    /**
     * 推送给当前租户下的全部在线用户。
     *
     * @param event 事件名
     * @param payload 消息内容
     */
    public void pushToTenant(String event, Object payload) {
        pushToTenant(RequestContext.tenantId(), event, payload);
    }

    /**
     * 推送给显式指定租户下的全部在线用户（适用于无 {@link RequestContext} 的后台任务）。
     *
     * @param tenantId 租户标识（不能为 {@code null}）
     * @param event 事件名
     * @param data 消息内容
     */
    public void pushToTenant(String tenantId, String event, Object data) {
        pushToTenantWithId(null, tenantId, event, data);
    }

    /**
     * 推送带事件 ID 的广播消息给指定租户下的全部在线用户。
     *
     * @param id 事件唯一标识，可为 {@code null}
     * @param tenantId 租户标识
     * @param event 事件名
     * @param data 消息内容
     */
    public void pushToTenantWithId(String id, String tenantId, String event, Object data) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        pushRelay.publish(new PushMessage(id, tenantId, null, event, json(data)));
    }

    private String json(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("push payload cannot be serialized as JSON", ex);
        }
    }
}
