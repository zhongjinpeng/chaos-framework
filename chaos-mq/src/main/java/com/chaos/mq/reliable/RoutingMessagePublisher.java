package com.chaos.mq.reliable;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.MessagePublisher;
import java.util.List;

/**
 * 先匹配本地路由，未命中的消息交给真实的消息发布器。
 *
 * @author Michael
 * @since 4.4.0
 */
public class RoutingMessagePublisher implements MessagePublisher {

    private final List<OutboxMessageRoute> routes;

    private final MessagePublisher fallback;

    /**
     * 创建路由发布器。
     *
     * @param routes 本地路由，按顺序匹配
     * @param fallback 未命中时使用的发布器，可为 {@code null}
     */
    public RoutingMessagePublisher(List<OutboxMessageRoute> routes, MessagePublisher fallback) {
        this.routes = List.copyOf(routes);
        this.fallback = fallback;
    }

    @Override
    public void publish(MessageEnvelope<?> message) {
        for (OutboxMessageRoute route : routes) {
            if (route.supports(message)) {
                route.deliver(message);
                return;
            }
        }
        if (fallback == null) {
            throw new MessagePublishException("no MessagePublisher is configured for topic " + message.topic());
        }
        fallback.publish(message);
    }
}
