package com.chaos.mq.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.idempotent.support.InMemoryIdempotentRepository;
import com.chaos.mq.MessageHeaders;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.consumer.listener.MessageListenerOrderly;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

/**
 * {@link RocketMqListenerContainerPostProcessor} 单元测试。
 */
class RocketMqListenerContainerPostProcessorTest {

    private final ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
            new InMemoryIdempotentRepository(100), true, "app", "app", Duration.ofHours(1), Duration.ofMinutes(1),
            com.chaos.mq.consumer.ContextHeaderTrustPolicy.trustAll());

    private final List<String> consumed = new ArrayList<>();

    @Test
    void shouldRestoreContextAndSkipDuplicatesPerConsumerGroup() {
        MessageListenerConcurrently groupA = concurrently("group-a", ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        MessageListenerConcurrently groupB = concurrently("group-b", ConsumeConcurrentlyStatus.CONSUME_SUCCESS);

        assertThat(groupA.consumeMessage(List.of(message("m1")), null))
                .isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        assertThat(groupA.consumeMessage(List.of(message("m1")), null))
                .isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        groupB.consumeMessage(List.of(message("m1")), null);

        assertThat(consumed).containsExactly("group-a:m1:tenant-r", "group-b:m1:tenant-r");
        assertThat(RequestContext.tenantId()).isNullOrEmpty();
    }

    @Test
    void shouldRedeliverFailedMessageAndAllowRetry() {
        assertThat(concurrently("g", ConsumeConcurrentlyStatus.RECONSUME_LATER)
                .consumeMessage(List.of(message("m2")), null)).isEqualTo(ConsumeConcurrentlyStatus.RECONSUME_LATER);
        assertThat(concurrently("g", ConsumeConcurrentlyStatus.CONSUME_SUCCESS)
                .consumeMessage(List.of(message("m2")), null)).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        assertThat(consumed).hasSize(2);
    }

    @Test
    void shouldNotDeadlockWithManuallyWrappedConsumer() {
        RocketMqMessageConsumerAdapter<String> manual = new RocketMqMessageConsumerAdapter<>(
                factory.wrap(envelope -> consumed.add(envelope.payload())),
                bytes -> new String(bytes, StandardCharsets.UTF_8));
        for (String group : List.of("app", "other")) {
            MessageListenerOrderly listener = (MessageListenerOrderly) RocketMqListenerContainerPostProcessor.wrap(
                    (MessageListenerOrderly) (messages, context) -> {
                        messages.forEach(manual::onMessage);
                        return ConsumeOrderlyStatus.SUCCESS;
                    }, factory, group);
            assertThat(listener.consumeMessage(List.of(message("m3")), null)).isEqualTo(ConsumeOrderlyStatus.SUCCESS);
        }
        assertThat(consumed).containsExactly("body", "body");
    }

    /**
     * 死信重放的消息带有目标消费组：目标消费组照常消费，其他消费组直接确认、不执行业务逻辑。
     */
    @Test
    void shouldSkipDeadLetterReplayTargetedAtAnotherGroup() {
        MessageExt replayed = message("m9");
        replayed.putUserProperty(MessageHeaders.REPLAY_TARGET_GROUP, "group-a");

        assertThat(concurrently("group-b", ConsumeConcurrentlyStatus.RECONSUME_LATER)
                .consumeMessage(List.of(replayed), null)).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        assertThat(consumed).isEmpty();

        assertThat(concurrently("group-a", ConsumeConcurrentlyStatus.CONSUME_SUCCESS)
                .consumeMessage(List.of(replayed), null)).isEqualTo(ConsumeConcurrentlyStatus.CONSUME_SUCCESS);
        assertThat(consumed).containsExactly("group-a:m9:tenant-r");
    }

    private MessageListenerConcurrently concurrently(String group, ConsumeConcurrentlyStatus status) {
        return (MessageListenerConcurrently) RocketMqListenerContainerPostProcessor.wrap(
                (MessageListenerConcurrently) (messages, context) -> {
                    consumed.add(group + ":" + messages.get(0).getUserProperty(MessageHeaders.MESSAGE_ID) + ":"
                            + RequestContext.tenantId());
                    return status;
                }, factory, group);
    }

    private static MessageExt message(String id) {
        MessageExt message = new MessageExt();
        message.setTopic("orders");
        message.setMsgId("broker-" + id);
        message.setBody("body".getBytes(StandardCharsets.UTF_8));
        message.putUserProperty(MessageHeaders.MESSAGE_ID, id);
        message.putUserProperty(ChaosHeaders.TENANT_ID, "tenant-r");
        return message;
    }
}
