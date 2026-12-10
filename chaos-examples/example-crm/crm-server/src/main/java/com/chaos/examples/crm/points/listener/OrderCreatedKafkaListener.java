package com.chaos.examples.crm.points.listener;

import com.chaos.examples.order.api.event.OrderCreatedIntegrationEvent;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import com.chaos.mq.kafka.KafkaMessageConsumerAdapter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 订单已创建事件的 Kafka 监听入口：把 Kafka 消息还原为框架消息信封，交给 {@link OrderCreatedPointsListener}。
 *
 * <p>业务消费者经 {@link ReliableMessageConsumerFactory#wrap} 包装：外层还原上游 trace / 租户 / 用户上下文，
 * 内层按 {@code consumerGroup + topic + messageId} 幂等去重（订单服务 Outbox 以事件 ID 作为消息 ID），
 * 消费组与幂等窗口由 {@code chaos.mq.consumer.*} 配置。</p>
 *
 * <p>示例默认不连接 Broker：只有 {@code example.order-events.consumer.enabled=true}（见 {@code kafka} profile）
 * 且类路径存在 Spring Kafka 时才注册本监听器，否则 CRM 可以在没有 Kafka 的环境下正常启动。
 * 消费失败时异常原样抛出，由 Kafka 容器的错误处理器重试或转入死信 topic。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Component
@ConditionalOnClass(name = "org.springframework.kafka.annotation.KafkaListener")
@ConditionalOnProperty(name = "example.order-events.consumer.enabled", havingValue = "true")
public class OrderCreatedKafkaListener {

    private final KafkaMessageConsumerAdapter<OrderCreatedIntegrationEvent> adapter;

    /**
     * 创建 Kafka 监听入口。
     *
     * @param reliableMessageConsumerFactory 可靠消费者工厂
     * @param orderCreatedPointsListener 订单已创建事件业务消费者
     */
    public OrderCreatedKafkaListener(
            ReliableMessageConsumerFactory reliableMessageConsumerFactory,
            OrderCreatedPointsListener orderCreatedPointsListener) {
        this.adapter = new KafkaMessageConsumerAdapter<>(reliableMessageConsumerFactory.wrap(orderCreatedPointsListener));
    }

    /**
     * 监听订单已创建主题。
     *
     * @param record Kafka 消息，值由 {@code JsonDeserializer} 反序列化为 {@link OrderCreatedIntegrationEvent}
     */
    @KafkaListener(topics = OrderCreatedIntegrationEvent.TOPIC, groupId = "${spring.application.name}")
    public void onMessage(ConsumerRecord<String, OrderCreatedIntegrationEvent> record) {
        adapter.onMessage(record);
    }
}
