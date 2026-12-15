package com.chaos.web.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.push.PushMessage;
import java.util.List;

/**
 * SSE 断线重连消息补发回调接口。
 *
 * <p>浏览器 {@code EventSource} 自动重连时会携带 {@code Last-Event-ID} 请求头；
 * 业务侧可按需注册本接口 Bean，从近期事件存储中捞取该客户端断线期间遗漏的消息并在建连后立即补发。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface PushReplayHandler {

    /**
     * 查询指定租户用户在 {@code lastEventId} 之后遗漏的待补发消息。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识
     * @param lastEventId 客户端最后成功接收的事件 ID
     * @return 按顺序补发的推送消息列表；无需补发时返回空列表
     */
    List<PushMessage> replay(String tenantId, String userId, String lastEventId);
}
