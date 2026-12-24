package com.chaos.mq.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.consumer.PullResult;
import org.apache.rocketmq.client.consumer.PullStatus;
import org.apache.rocketmq.client.consumer.store.OffsetStore;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * rocketmq-client 死信队列访问实现的委托与错误翻译测试（客户端为 mock，未连接真实 broker）。
 */
@SuppressWarnings("deprecation")
class ClientRocketMqDeadLetterQueueTest {

    private static final String DLQ = "%DLQ%crm-service";

    private final DefaultMQPullConsumer consumer = mock(DefaultMQPullConsumer.class);

    private final DefaultMQProducer producer = mock(DefaultMQProducer.class);

    private final ClientRocketMqDeadLetterQueue queue =
            new ClientRocketMqDeadLetterQueue(consumer, producer, Duration.ofSeconds(3));

    private final MessageQueue mq = new MessageQueue(DLQ, "broker-a", 0);

    /**
     * 死信 topic 不存在（消费组还没有死信）时返回空集合；其他错误不能被当成"没有死信"。
     */
    @Test
    void shouldTreatMissingTopicAsEmptyButSurfaceOtherErrors() throws Exception {
        when(consumer.fetchSubscribeMessageQueues(DLQ)).thenReturn(Set.of(mq));
        assertThat(queue.queues(DLQ)).containsExactly(mq);

        when(consumer.fetchSubscribeMessageQueues(DLQ)).thenThrow(new MQClientException(
                "Can not find Message Queue for this topic",
                new MQClientException(ResponseCode.TOPIC_NOT_EXIST, "No topic route info")));
        assertThat(queue.queues(DLQ)).isEmpty();

        when(consumer.fetchSubscribeMessageQueues("%DLQ%other"))
                .thenThrow(new MQClientException("connect to namesrv failed", null));
        assertThatThrownBy(() -> queue.queues("%DLQ%other")).isInstanceOf(IllegalStateException.class);
    }

    /**
     * 位点查询与提交委托给拉取消费者，提交后立即持久化到 broker。
     */
    @Test
    void shouldDelegateOffsetsAndPersistCommit() throws Exception {
        OffsetStore offsetStore = mock(OffsetStore.class);
        when(consumer.getOffsetStore()).thenReturn(offsetStore);
        when(consumer.minOffset(mq)).thenReturn(3L);
        when(consumer.maxOffset(mq)).thenReturn(9L);
        when(consumer.fetchConsumeOffset(mq, true)).thenReturn(-1L);

        assertThat(queue.minOffset(mq)).isEqualTo(3L);
        assertThat(queue.maxOffset(mq)).isEqualTo(9L);
        assertThat(queue.committedOffset(mq)).isEqualTo(-1L);
        queue.commit(Map.of(mq, 5L));

        InOrder order = inOrder(consumer, offsetStore);
        order.verify(consumer).updateConsumeOffset(mq, 5L);
        order.verify(offsetStore).persist(mq);

        when(consumer.maxOffset(mq)).thenThrow(new MQClientException("broker down", null));
        assertThatThrownBy(() -> queue.maxOffset(mq)).isInstanceOf(IllegalStateException.class);
    }

    /**
     * 只有 FOUND 才返回消息；拉取异常翻译为 IllegalStateException。
     */
    @Test
    void shouldPullFromExactOffset() throws Exception {
        MessageExt message = new MessageExt();
        when(consumer.pull(mq, "*", 4L, 16)).thenReturn(
                new PullResult(PullStatus.FOUND, 5L, 0L, 9L, List.of(message)));
        when(consumer.pull(mq, "*", 9L, 16)).thenReturn(new PullResult(PullStatus.NO_NEW_MSG, 9L, 0L, 9L, null));
        when(consumer.pull(mq, "*", 99L, 1)).thenThrow(new MQClientException("offset illegal", null));

        assertThat(queue.pull(mq, 4L, 16)).containsExactly(message);
        assertThat(queue.pull(mq, 9L, 16)).isEmpty();
        assertThatThrownBy(() -> queue.pull(mq, 99L, 0)).isInstanceOf(IllegalStateException.class);
    }

    /**
     * 消息已写入主节点即视为发送成功；其余状态、空结果与发送异常都算失败，重放停在该消息。
     */
    @Test
    void shouldOnlyAcceptSendStatusesStoredOnMaster() throws Exception {
        Message message = new Message("order.created", new byte[0]);
        for (SendStatus accepted : List.of(SendStatus.SEND_OK, SendStatus.FLUSH_SLAVE_TIMEOUT,
                SendStatus.SLAVE_NOT_AVAILABLE)) {
            when(producer.send(any(Message.class), anyLong())).thenReturn(result(accepted));
            assertThatCode(() -> queue.send(message)).as(accepted.name()).doesNotThrowAnyException();
        }
        verify(producer, org.mockito.Mockito.times(3)).send(message, 3_000L);

        when(producer.send(any(Message.class), anyLong())).thenReturn(result(SendStatus.FLUSH_DISK_TIMEOUT));
        assertThatThrownBy(() -> queue.send(message)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FLUSH_DISK_TIMEOUT");
        when(producer.send(any(Message.class), anyLong())).thenReturn(null);
        assertThatThrownBy(() -> queue.send(message)).isInstanceOf(IllegalStateException.class);
        when(producer.send(any(Message.class), anyLong())).thenThrow(new MQClientException("no route", null));
        assertThatThrownBy(() -> queue.send(message)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no route");
    }

    /**
     * 关闭时只关闭自己创建的拉取消费者，应用的生产者不受影响。
     */
    @Test
    void shouldCloseOnlyThePullConsumer() {
        queue.close();

        verify(consumer).shutdown();
        verify(producer, never()).shutdown();
        assertThatThrownBy(() -> ClientRocketMqDeadLetterQueue.open(producer, " ", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static SendResult result(SendStatus status) {
        SendResult result = new SendResult();
        result.setSendStatus(status);
        return result;
    }
}
