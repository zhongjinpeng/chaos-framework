package com.chaos.web.reactive.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.push.PushMessage;
import reactor.core.publisher.Flux;

/**
 * WebFlux SSE 断线重连消息补发回调，业务按需注册 Bean。实现不得阻塞订阅线程。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface ReactivePushReplayHandler {

    /**
     * 查询 {@code lastEventId} 之后遗漏的消息。
     *
     * @param tenantId 租户标识
     * @param userId 用户标识
     * @param lastEventId 客户端最后收到的事件 ID
     * @return 按顺序补发的消息
     */
    Flux<PushMessage> replay(String tenantId, String userId, String lastEventId);
}
