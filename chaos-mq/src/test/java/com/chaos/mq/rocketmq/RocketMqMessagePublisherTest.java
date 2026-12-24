package com.chaos.mq.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.RawJsonPayload;
import java.util.Map;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.Message;

/**
 * RocketMQ 发布器发送确认测试。
 */
class RocketMqMessagePublisherTest {

    private final RocketMQTemplate template = mock(RocketMQTemplate.class);

    /**
     * SEND_OK 时正常返回。
     */
    @Test
    void shouldAcceptSendOk() {
        when(template.syncSend(eq("order.created:created"), any(Message.class), anyLong())).thenReturn(result(SendStatus.SEND_OK));

        assertThatCode(() -> new RocketMqMessagePublisher(template).publish(envelope())).doesNotThrowAnyException();
    }

    /**
     * 非 SEND_OK 状态必须视为失败。
     */
    @Test
    void shouldRejectNonOkStatus() {
        when(template.syncSend(any(String.class), any(Message.class), anyLong()))
                .thenReturn(result(SendStatus.FLUSH_DISK_TIMEOUT));

        assertThatThrownBy(() -> new RocketMqMessagePublisher(template).publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("FLUSH_DISK_TIMEOUT");
    }

    /**
     * FLUSH_SLAVE_TIMEOUT / SLAVE_NOT_AVAILABLE 时消息已写入主节点，按已发送处理；重试只会造成重复投递。
     */
    @Test
    void shouldAcceptStatusesWhereMasterAlreadyStoredTheMessage() {
        for (SendStatus status : new SendStatus[] {SendStatus.FLUSH_SLAVE_TIMEOUT, SendStatus.SLAVE_NOT_AVAILABLE}) {
            when(template.syncSend(any(String.class), any(Message.class), anyLong())).thenReturn(result(status));

            assertThatCode(() -> new RocketMqMessagePublisher(template).publish(envelope()))
                    .as(status.name())
                    .doesNotThrowAnyException();
        }
    }

    /**
     * 没有返回发送结果时视为失败。
     */
    @Test
    void shouldRejectMissingSendResult() {
        when(template.syncSend(any(String.class), any(Message.class), anyLong())).thenReturn(null);

        assertThatThrownBy(() -> new RocketMqMessagePublisher(template).publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("status=null");
    }

    /**
     * 发送异常应包装为 MessagePublishException。
     */
    @Test
    void shouldWrapSendException() {
        when(template.syncSend(any(String.class), any(Message.class), anyLong()))
                .thenThrow(new IllegalStateException("nameserver unavailable"));

        assertThatThrownBy(() -> new RocketMqMessagePublisher(template).publish(envelope()))
                .isInstanceOf(MessagePublishException.class)
                .hasMessageContaining("nameserver unavailable");
    }

    /**
     * 带顺序键时使用 syncSendOrderly，按顺序键选择队列。
     */
    @Test
    void shouldSendOrderlyWithOrderingKey() {
        when(template.syncSendOrderly(eq("order.created:created"), any(Message.class), eq("ORD-1"), anyLong()))
                .thenReturn(result(SendStatus.SEND_OK));

        assertThatCode(() -> new RocketMqMessagePublisher(template).publish(envelope().withOrderingKey("ORD-1")))
                .doesNotThrowAnyException();
        verify(template).syncSendOrderly(eq("order.created:created"), any(Message.class), eq("ORD-1"), anyLong());
        verify(template, never()).syncSend(any(String.class), any(Message.class), anyLong());
    }

    /**
     * 原样透传的 JSON 载荷按字符串发送，RocketMQ 直接写出其字节，不会被再编码成 JSON 字符串。
     */
    @Test
    void shouldSendRawJsonPayloadAsPlainText() {
        ArgumentCaptor<Message<?>> captor = ArgumentCaptor.forClass(Message.class);
        when(template.syncSend(any(String.class), captor.capture(), anyLong())).thenReturn(result(SendStatus.SEND_OK));

        new RocketMqMessagePublisher(template).publish(new MessageEnvelope<>("msg-1", "order.created", null,
                new RawJsonPayload("{\"orderNo\":\"ORD-1\"}"), Map.of(), null));

        assertThat(captor.getValue().getPayload()).isEqualTo("{\"orderNo\":\"ORD-1\"}");
    }

    private static SendResult result(SendStatus status) {
        SendResult result = new SendResult();
        result.setSendStatus(status);
        return result;
    }

    private static MessageEnvelope<String> envelope() {
        return new MessageEnvelope<>("msg-1", "order.created", "created", "payload", Map.of(), null);
    }
}
