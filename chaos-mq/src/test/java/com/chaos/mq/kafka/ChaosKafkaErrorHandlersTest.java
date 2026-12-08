package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.chaos.mq.consumer.MessageRetryLaterException;
import java.time.Duration;
import java.util.List;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.core.NestedRuntimeException;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;

/**
 * {@link ChaosKafkaErrorHandlers} 单元测试。
 */
class ChaosKafkaErrorHandlersTest {

    private final ConsumerRecord<String, String> record = new ConsumerRecord<>("orders", 0, 1L, "k", "v");

    /**
     * 占位未释放时，无论重试多少次都不能跳过消息。
     */
    @Test
    void shouldNeverSkipMessageHeldByAnotherConsumer() {
        for (CommonErrorHandler handler : List.of(
                ChaosKafkaErrorHandlers.createDefault(),
                ChaosKafkaErrorHandlers.create(null, 1L, Duration.ZERO, false, ""))) {
            for (int attempt = 0; attempt < 30; attempt++) {
                assertThat(skipped(handler, new MessageRetryLaterException("held"))).isFalse();
            }
        }
    }

    /**
     * 等待占位之后出现的真实业务失败仍按原有次数重试，不会变成无限重试。
     */
    @Test
    void shouldKeepBoundedRetriesForRealFailures() {
        CommonErrorHandler handler = ChaosKafkaErrorHandlers.create(null, 1L, Duration.ZERO, false, "");
        assertThat(skipped(handler, new MessageRetryLaterException("held"))).isFalse();
        assertThat(skipped(handler, new IllegalStateException("boom"))).isFalse();
        assertThat(skipped(handler, new IllegalStateException("boom"))).isTrue();
    }

    private boolean skipped(CommonErrorHandler handler, RuntimeException cause) {
        try {
            handler.handleRemaining(new ListenerExecutionFailedException("listener failed", cause), List.of(record),
                    mock(Consumer.class), mock(MessageListenerContainer.class));
            return true;
        } catch (NestedRuntimeException ex) {
            // Spring Kafka 用包级私有的 RecordInRetryException 表示消息已回退、等待重投
            assertThat(ex).hasMessageContaining("Record in retry");
            return false;
        }
    }
}
