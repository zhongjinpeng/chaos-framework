package com.chaos.core.push;

import com.chaos.core.annotation.Beta;
import java.util.function.Consumer;

/**
 * 把推送消息转发给所有应用实例：用户的长连接可能在任意一个实例上。
 *
 * <p>单实例使用 {@link LocalPushRelay}；多实例使用 chaos-redis 的 {@code RedisPushRelay}（Redis Pub/Sub）。
 * 投递语义是“尽力而为”：没有在线连接或实例重启期间的消息会丢失，需要必达的业务数据应由客户端重连后主动查询。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface PushRelay {

    /**
     * 发布消息，所有实例的订阅者都会收到（包括本实例）。
     *
     * @param message 消息
     */
    void publish(PushMessage message);

    /**
     * 订阅消息。
     *
     * @param subscriber 订阅者
     */
    void subscribe(Consumer<PushMessage> subscriber);
}
