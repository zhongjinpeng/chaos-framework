package com.chaos.mq.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.DirectFieldAccessor;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;

/**
 * 容器工厂后置处理器测试：拦截器必须在事务内调用，且保留业务已有的容器定制器。
 */
class KafkaContainerFactoryPostProcessorTest {

    @Test
    void shouldInterceptInsideTransactionAndKeepExistingCustomizer() {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(Map.of()));
        AtomicInteger customized = new AtomicInteger();
        factory.setContainerCustomizer(container -> customized.incrementAndGet());
        ChaosKafkaRecordInterceptor<Object, Object> interceptor = new ChaosKafkaRecordInterceptor<>(
                null, false, "app", "app", Duration.ofHours(1), Duration.ofMinutes(1));
        KafkaContainerFactoryPostProcessor processor = new KafkaContainerFactoryPostProcessor(() -> interceptor, () -> null);

        processor.postProcessAfterInitialization(factory, "kafkaListenerContainerFactory");
        // 重复处理不能把自己再包一层
        processor.postProcessAfterInitialization(factory, "kafkaListenerContainerFactory");
        ConcurrentMessageListenerContainer<Object, Object> container = factory.createContainer("order.events");

        assertThat(customized).hasValue(1);
        assertThat(new DirectFieldAccessor(container).getPropertyValue("interceptBeforeTx")).isEqualTo(false);
    }

    @Test
    void shouldLeaveFactoryUntouchedWithoutInterceptor() {
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(Map.of()));

        new KafkaContainerFactoryPostProcessor(() -> null, () -> null)
                .postProcessAfterInitialization(factory, "kafkaListenerContainerFactory");
        ConcurrentMessageListenerContainer<Object, Object> container = factory.createContainer("order.events");

        assertThat(new DirectFieldAccessor(container).getPropertyValue("interceptBeforeTx")).isEqualTo(true);
    }
}
