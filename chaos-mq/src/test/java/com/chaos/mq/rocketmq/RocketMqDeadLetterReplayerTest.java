package com.chaos.mq.rocketmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.mq.MessageHeaders;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageConst;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.junit.jupiter.api.Test;

/**
 * RocketMQ 死信查看与重放测试（用内存中的死信队列替身，不依赖 broker）。
 */
class RocketMqDeadLetterReplayerTest {

    private static final String GROUP = "crm-service";

    private static final String DLQ = "%DLQ%" + GROUP;

    private final FakeDeadLetterQueue queue = new FakeDeadLetterQueue();

    private final RocketMqDeadLetterReplayer replayer = new RocketMqDeadLetterReplayer(() -> queue);

    /**
     * 待重放条数按队列统计，从已提交位点算起；消费组没有死信 topic 时为空。
     */
    @Test
    void shouldCountPendingFromCommittedOffset() {
        queue.add(0, deadLetter("m1", "order.created"));
        queue.add(0, deadLetter("m2", "order.created"));
        queue.add(1, deadLetter("m3", "order.created"));
        queue.committed.put(queue.queue(0), 1L);

        assertThat(replayer.pending(GROUP)).containsExactly(Map.entry("broker-a:0", 1L), Map.entry("broker-a:1", 1L));
        assertThat(new RocketMqDeadLetterReplayer(FakeDeadLetterQueue::new).pending(GROUP)).isEmpty();
        assertThat(queue.closed).isEqualTo(1);
    }

    /**
     * 查看死信只返回摘要，不推进重放进度。
     */
    @Test
    void shouldPeekWithoutMovingProgress() {
        queue.add(0, deadLetter("m1", "order.created"));
        queue.add(0, deadLetter("m2", "order.paid"));

        List<RocketMqDeadLetterReplayer.DeadLetter> items = replayer.peek(GROUP, 10);

        assertThat(items).extracting(RocketMqDeadLetterReplayer.DeadLetter::messageId).containsExactly("m1", "m2");
        assertThat(items).extracting(RocketMqDeadLetterReplayer.DeadLetter::originalTopic)
                .containsExactly("order.created", "order.paid");
        assertThat(items.getFirst().queue()).isEqualTo("broker-a:0");
        assertThat(items.getFirst().reconsumeTimes()).isEqualTo(16);
        assertThat(replayer.peek(GROUP, 1)).hasSize(1);
        assertThat(queue.committed).isEmpty();
        assertThat(queue.sent).isEmpty();
    }

    /**
     * 重放把消息发回原 topic：消息体、标签、业务键、业务头与消息 ID 原样保留，带上目标消费组，去掉 broker 系统属性；
     * 只推进已确认的位点，受 limit 限制。
     */
    @Test
    void shouldReplayToOriginalTopicAndCommitProgress() {
        queue.add(0, deadLetter("m1", "order.created"));
        queue.add(0, deadLetter("m2", "order.created"));
        queue.add(1, deadLetter("m3", "order.created"));

        assertThat(replayer.replay(GROUP, 2)).isEqualTo(2);

        assertThat(queue.sent).hasSize(2);
        Message first = queue.sent.getFirst();
        assertThat(first.getTopic()).isEqualTo("order.created");
        assertThat(first.getTags()).isEqualTo("created");
        assertThat(first.getKeys()).isEqualTo("ORD-m1");
        assertThat(new String(first.getBody(), StandardCharsets.UTF_8)).isEqualTo("body-m1");
        assertThat(first.getUserProperty(MessageHeaders.MESSAGE_ID)).isEqualTo("m1");
        assertThat(first.getUserProperty(ChaosHeaders.TENANT_ID)).isEqualTo("tenant-a");
        assertThat(first.getUserProperty(MessageHeaders.REPLAY_TARGET_GROUP)).isEqualTo(GROUP);
        assertThat(first.getProperty(MessageConst.PROPERTY_RETRY_TOPIC)).isNull();
        assertThat(first.getProperty(MessageConst.PROPERTY_DLQ_ORIGIN_TOPIC)).isNull();
        assertThat(queue.committed).containsExactly(Map.entry(queue.queue(0), 2L));

        assertThat(replayer.pending(GROUP)).containsEntry("broker-a:0", 0L).containsEntry("broker-a:1", 1L);
        assertThat(replayer.replay(GROUP, 10)).isEqualTo(1);
        assertThat(replayer.replay(GROUP, 10)).isZero();
    }

    /**
     * 发布方没有写框架消息 ID 时，重放固定使用原始 RocketMQ 消息 ID，保证消费端幂等键不变；
     * 原 topic 只有 RETRY_TOPIC 属性（4.x broker）时同样可以重放。
     */
    @Test
    void shouldFallBackToOriginalMessageIdAndRetryTopic() {
        MessageExt legacy = new MessageExt();
        legacy.setTopic(DLQ);
        legacy.setMsgId("dlq-msg-id");
        legacy.setBody("legacy".getBytes(StandardCharsets.UTF_8));
        legacy.putUserProperty("biz", "1");
        legacy.getProperties().put(MessageConst.PROPERTY_RETRY_TOPIC, "order.legacy");
        legacy.getProperties().put(MessageConst.PROPERTY_ORIGIN_MESSAGE_ID, "origin-msg-id");
        legacy.getProperties().put(MessageHeaders.REPLAY_TARGET_GROUP, "stale-group");
        queue.add(0, legacy);

        assertThat(replayer.replay(GROUP, 10)).isEqualTo(1);

        Message sent = queue.sent.getFirst();
        assertThat(sent.getTopic()).isEqualTo("order.legacy");
        assertThat(sent.getUserProperty(MessageHeaders.MESSAGE_ID)).isEqualTo("origin-msg-id");
        assertThat(sent.getUserProperty(MessageHeaders.REPLAY_TARGET_GROUP)).isEqualTo(GROUP);
        assertThat(sent.getUserProperty("biz")).isEqualTo("1");
    }

    /**
     * 发送失败时停在失败的消息：此前已确认的进度保存，失败及之后的消息留待下次重放。
     */
    @Test
    void shouldStopAtFailedMessageAndKeepConfirmedProgress() {
        queue.add(0, deadLetter("m1", "order.created"));
        queue.add(0, deadLetter("m2", "order.created"));
        queue.add(0, deadLetter("m3", "order.created"));
        queue.failOnMessageId = "m2";

        assertThatThrownBy(() -> replayer.replay(GROUP, 10))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("failed to replay dead letter");

        assertThat(queue.sent).hasSize(1);
        assertThat(queue.committed).containsExactly(Map.entry(queue.queue(0), 1L));
        queue.failOnMessageId = null;
        assertThat(replayer.replay(GROUP, 10)).isEqualTo(2);
    }

    /**
     * 无法确定原 topic 的死信不能猜测去向；消费组名不合法时直接拒绝。
     */
    @Test
    void shouldRejectUnknownOriginAndIllegalGroup() {
        MessageExt orphan = new MessageExt();
        orphan.setTopic(DLQ);
        orphan.setMsgId("orphan");
        orphan.setBody(new byte[0]);
        orphan.putUserProperty("biz", "1");
        orphan.getProperties().put(MessageConst.PROPERTY_RETRY_TOPIC, "%RETRY%" + GROUP);
        queue.add(0, orphan);

        assertThatThrownBy(() -> replayer.replay(GROUP, 10))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("original topic");
        assertThat(queue.committed).isEmpty();
        assertThat(replayer.peek(GROUP, 10).getFirst().originalTopic()).isNull();
        assertThatThrownBy(() -> replayer.pending(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> replayer.replay("%DLQ%other", 1)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 端点返回待重放条数与摘要，并限制单次重放条数。
     */
    @Test
    @SuppressWarnings("unchecked")
    void endpointShouldExposePendingAndReplay() {
        queue.add(0, deadLetter("m1", "order.created"));
        queue.add(1, deadLetter("m2", "order.created"));
        RocketMqDeadLetterEndpoint endpoint = new RocketMqDeadLetterEndpoint(replayer);

        Map<String, Object> pending = endpoint.pending(GROUP, null);
        assertThat(pending).containsEntry("consumerGroup", GROUP).containsEntry("pending", 2L);
        assertThat((List<Object>) pending.get("items")).hasSize(2);

        assertThat(endpoint.replay(GROUP, 1)).containsEntry("replayed", 1).containsEntry("limit", 1);
        assertThat(endpoint.replay(GROUP, null)).containsEntry("replayed", 1).containsEntry("limit", 100);
        assertThat(endpoint.replay(GROUP, 5_000)).containsEntry("replayed", 0).containsEntry("limit", 1_000);
    }

    private static MessageExt deadLetter(String messageId, String originalTopic) {
        MessageExt message = new MessageExt();
        message.setTopic(DLQ);
        message.setMsgId("broker-" + messageId);
        message.setTags("created");
        message.setKeys("ORD-" + messageId);
        message.setBody(("body-" + messageId).getBytes(StandardCharsets.UTF_8));
        message.setReconsumeTimes(16);
        message.setBornTimestamp(1_700_000_000_000L);
        message.setStoreTimestamp(1_700_000_100_000L);
        message.putUserProperty(MessageHeaders.MESSAGE_ID, messageId);
        message.putUserProperty(ChaosHeaders.TENANT_ID, "tenant-a");
        message.getProperties().put(MessageConst.PROPERTY_DLQ_ORIGIN_TOPIC, originalTopic);
        message.getProperties().put(MessageConst.PROPERTY_RETRY_TOPIC, originalTopic);
        return message;
    }

    /**
     * 内存中的死信队列替身。
     */
    private static final class FakeDeadLetterQueue implements RocketMqDeadLetterQueue {

        private final Map<MessageQueue, List<MessageExt>> messages = new LinkedHashMap<>();

        private final Map<MessageQueue, Long> committed = new HashMap<>();

        private final List<Message> sent = new ArrayList<>();

        private String failOnMessageId;

        private int closed;

        MessageQueue queue(int queueId) {
            return new MessageQueue(DLQ, "broker-a", queueId);
        }

        void add(int queueId, MessageExt message) {
            List<MessageExt> list = messages.computeIfAbsent(queue(queueId), key -> new ArrayList<>());
            message.setQueueId(queueId);
            message.setQueueOffset(list.size());
            list.add(message);
        }

        @Override
        public Collection<MessageQueue> queues(String deadLetterTopic) {
            assertThat(deadLetterTopic).isEqualTo(DLQ);
            // 故意乱序返回，验证重放器按 broker、队列号排序
            List<MessageQueue> queues = new ArrayList<>(messages.keySet());
            java.util.Collections.reverse(queues);
            return queues;
        }

        @Override
        public long minOffset(MessageQueue queue) {
            return 0;
        }

        @Override
        public long maxOffset(MessageQueue queue) {
            return messages.get(queue).size();
        }

        @Override
        public long committedOffset(MessageQueue queue) {
            return committed.getOrDefault(queue, -1L);
        }

        @Override
        public List<MessageExt> pull(MessageQueue queue, long offset, int maxCount) {
            List<MessageExt> list = messages.get(queue);
            int from = (int) Math.min(offset, list.size());
            return new ArrayList<>(list.subList(from, Math.min(list.size(), from + maxCount)));
        }

        @Override
        public void commit(Map<MessageQueue, Long> offsets) {
            committed.putAll(offsets);
        }

        @Override
        public void send(Message message) {
            if (message.getUserProperty(MessageHeaders.MESSAGE_ID).equals(failOnMessageId)) {
                throw new IllegalStateException("broker busy");
            }
            sent.add(message);
        }

        @Override
        public void close() {
            closed++;
        }
    }
}
