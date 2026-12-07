package com.chaos.mq.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;

/**
 * {@link RocketMqMessageConsumerAdapter} 单元测试：验证与发布端头部约定一致、系统属性不进入信封。
 *
 * @author Michael
 * @since 1.0.0
 */
class RocketMqMessageConsumerAdapterTest {

    @Test
    void shouldRestoreEnvelopeAndDropSystemProperties() {
        MessageExt message = new MessageExt();
        message.setTopic("order-paid");
        message.setTags("vip");
        message.setBody("body".getBytes(StandardCharsets.UTF_8));
        message.setBornTimestamp(1_700_000_000_000L);
        message.putUserProperty(MessageHeaders.MESSAGE_ID, "msg-1");
        message.putUserProperty(ChaosHeaders.TENANT_ID, "tenant-a");
        message.setKeys("business-key");
        List<MessageEnvelope<String>> received = new ArrayList<>();

        new RocketMqMessageConsumerAdapter<String>(received::add, bytes -> new String(bytes, StandardCharsets.UTF_8))
                .onMessage(message);

        MessageEnvelope<String> envelope = received.get(0);
        assertThat(envelope.messageId()).isEqualTo("msg-1");
        assertThat(envelope.topic()).isEqualTo("order-paid");
        assertThat(envelope.tag()).isEqualTo("vip");
        assertThat(envelope.payload()).isEqualTo("body");
        assertThat(envelope.createdAt()).isEqualTo(Instant.ofEpochMilli(1_700_000_000_000L));
        assertThat(envelope.headers()).containsEntry(ChaosHeaders.TENANT_ID, "tenant-a")
                .doesNotContainKeys(MessageHeaders.MESSAGE_ID, MessageConst.PROPERTY_KEYS, MessageConst.PROPERTY_TAGS);
    }

    @Test
    void shouldFallBackToBrokerMessageIdWhenHeaderMissing() {
        MessageExt message = new MessageExt();
        message.setTopic("order-paid");
        message.setMsgId("broker-id-1");

        MessageEnvelope<String> envelope = RocketMqMessageConsumerAdapter.toEnvelope(message, bytes -> "unused");

        assertThat(envelope.messageId()).isEqualTo("broker-id-1");
        assertThat(envelope.payload()).isNull();
    }
}
