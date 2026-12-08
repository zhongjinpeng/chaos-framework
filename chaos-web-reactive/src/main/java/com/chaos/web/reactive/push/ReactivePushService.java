package com.chaos.web.reactive.push;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.push.PushMessage;
import com.chaos.core.push.PushRelay;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux 业务代码使用的推送入口。转发可能访问 Redis，在弹性线程池执行；返回的 {@code Mono} 订阅后才发送。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ReactivePushService {

    private final PushRelay pushRelay;

    private final ObjectMapper objectMapper;

    /**
     * 创建推送服务。
     *
     * @param pushRelay 推送转发
     * @param objectMapper JSON 序列化
     */
    public ReactivePushService(PushRelay pushRelay, ObjectMapper objectMapper) {
        this.pushRelay = Objects.requireNonNull(pushRelay, "pushRelay must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    /**
     * 推送给当前请求租户下的指定用户。
     *
     * @param userId 用户 ID
     * @param event 事件名
     * @param payload 消息内容
     * @return 发送完成信号
     */
    public Mono<Void> pushToUser(String userId, String event, Object payload) {
        return currentTenant().flatMap(tenantId -> pushToUser(null, tenantId, userId, event, payload));
    }

    /**
     * 推送给指定租户下的指定用户。
     *
     * @param id 事件唯一标识，供断线补发对齐，可为 {@code null}
     * @param tenantId 租户标识，平台级用户传空字符串
     * @param userId 用户 ID
     * @param event 事件名
     * @param payload 消息内容
     * @return 发送完成信号
     */
    public Mono<Void> pushToUser(String id, String tenantId, String userId, String event, Object payload) {
        if (userId == null || userId.isBlank()) {
            return Mono.error(new IllegalArgumentException("userId must not be blank"));
        }
        return publish(id, tenantId, userId, event, payload);
    }

    /**
     * 推送给当前请求租户下的全部在线用户。
     *
     * @param event 事件名
     * @param payload 消息内容
     * @return 发送完成信号
     */
    public Mono<Void> pushToTenant(String event, Object payload) {
        return currentTenant().flatMap(tenantId -> pushToTenant(null, tenantId, event, payload));
    }

    /**
     * 推送给指定租户下的全部在线用户。
     *
     * @param id 事件唯一标识，可为 {@code null}
     * @param tenantId 租户标识
     * @param event 事件名
     * @param payload 消息内容
     * @return 发送完成信号
     */
    public Mono<Void> pushToTenant(String id, String tenantId, String event, Object payload) {
        return publish(id, tenantId, null, event, payload);
    }

    private Mono<Void> publish(String id, String tenantId, String userId, String event, Object payload) {
        return Mono.<Void>fromRunnable(() ->
                        pushRelay.publish(new PushMessage(id, tenantId, userId, event, json(payload))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private static Mono<String> currentTenant() {
        return ReactiveRequestContext.current().map(RequestContextSnapshot::tenantId).defaultIfEmpty("");
    }

    private String json(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("push payload cannot be serialized as JSON", ex);
        }
    }
}
