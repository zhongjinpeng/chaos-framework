package com.chaos.mq.reliable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessagePublishException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 本地路由与真实发布器的分流测试。
 *
 * @author Michael
 * @since 4.4.0
 */
class RoutingMessagePublisherTest {

    private final List<String> local = new ArrayList<>();

    private final List<String> remote = new ArrayList<>();

    private final OutboxMessageRoute route = new OutboxMessageRoute() {
        @Override
        public boolean supports(MessageEnvelope<?> message) {
            return "local".equals(message.topic());
        }

        @Override
        public void deliver(MessageEnvelope<?> message) {
            local.add(message.messageId());
        }
    };

    @Test
    void matchedMessagesShouldStayLocalAndOthersGoToTheTransport() {
        RoutingMessagePublisher publisher = new RoutingMessagePublisher(List.of(route),
                message -> remote.add(message.messageId()));

        publisher.publish(message("1", "local"));
        publisher.publish(message("2", "orders"));

        assertThat(local).containsExactly("1");
        assertThat(remote).containsExactly("2");
    }

    @Test
    void unmatchedMessageWithoutTransportShouldFailInsteadOfBeingLost() {
        RoutingMessagePublisher publisher = new RoutingMessagePublisher(List.of(route), null);

        assertThatThrownBy(() -> publisher.publish(message("2", "orders")))
                .isInstanceOf(MessagePublishException.class).hasMessageContaining("orders");
    }

    private static MessageEnvelope<String> message(String id, String topic) {
        return new MessageEnvelope<>(id, topic, null, "payload", Map.of(), null);
    }
}
