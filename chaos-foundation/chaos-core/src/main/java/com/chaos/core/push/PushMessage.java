package com.chaos.core.push;

import com.chaos.core.annotation.Beta;
import java.util.Objects;

/**
 * 推送给在线客户端的消息。
 *
 * @param id 事件唯一标识，对应 SSE 的 {@code id:} 字段（供断线重连 {@code Last-Event-ID} 识别），可为 {@code null}
 * @param tenantId 租户；只推送给该租户下的连接
 * @param userId 用户；为 {@code null} 时推送给租户下所有在线用户
 * @param event 事件名，对应 SSE 的 {@code event:} 字段，前端按事件名分别处理
 * @param data 消息内容（JSON 文本）
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record PushMessage(String id, String tenantId, String userId, String event, String data) {

    /**
     * 兼容不指定事件 ID 的四参构造签名。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识，可为 {@code null}
     * @param event 事件名
     * @param data 消息内容
     */
    public PushMessage(String tenantId, String userId, String event, String data) {
        this(null, tenantId, userId, event, data);
    }

    /**
     * 校验必填字段。
     */
    public PushMessage {
        if (id != null && id.isBlank()) {
            id = null;
        }
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (event == null || event.isBlank()) {
            throw new IllegalArgumentException("event must not be blank");
        }
        Objects.requireNonNull(data, "data must not be null");
    }

    /**
     * 复制当前消息并指定事件 ID。
     *
     * @param id 事件 ID
     * @return 新消息
     */
    public PushMessage withId(String id) {
        return new PushMessage(id, this.tenantId, this.userId, this.event, this.data);
    }
}
