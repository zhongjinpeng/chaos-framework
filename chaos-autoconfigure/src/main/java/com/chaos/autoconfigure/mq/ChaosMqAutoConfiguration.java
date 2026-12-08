package com.chaos.autoconfigure.mq;

import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.jdbc.JdbcOutboxMessageRepository;
import com.chaos.mq.jdbc.OutboxSchemaVerifier;
import com.chaos.mq.kafka.ChaosKafkaErrorHandlers;
import com.chaos.mq.kafka.ChaosKafkaRecordInterceptor;
import com.chaos.mq.kafka.KafkaContainerFactoryPostProcessor;
import com.chaos.mq.kafka.KafkaDeadLetterEndpoint;
import com.chaos.mq.kafka.KafkaDeadLetterReplayer;
import com.chaos.mq.kafka.KafkaMessagePublisher;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.rocketmq.RocketMqListenerContainerPostProcessor;
import com.chaos.mq.rocketmq.RocketMqMessagePublisher;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.kafka.transaction.KafkaAwareTransactionManager;

/**
 * MQ adapter 自动装配。
 *
 * <p>本类负责基础设施 Bean：Kafka/RocketMQ {@link MessagePublisher}（真实 transport）和 JDBC
 * {@link OutboxMessageRepository}。outbox 写入端和派发器在 {@link ChaosMqOutboxAutoConfiguration} 中装配，
 * 拆成两个自动装配类是为了让 {@code @ConditionalOnBean} 能稳定看到这里注册的 Bean。</p>
 *
 * <p>可选中间件的 Bean 放在带 {@code @ConditionalOnClass} 的嵌套配置里：如果写在顶层方法上，
 * classpath 缺少 Kafka 或 RocketMQ 时，Spring 反射顶层配置类的方法签名会直接失败。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
        "org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration"
})
@EnableConfigurationProperties(ChaosMqProperties.class)
@ConditionalOnClass(name = "com.chaos.mq.MessagePublisher")
public class ChaosMqAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosMqAutoConfiguration.class);

    /**
     * 注册可靠消费者工厂：Kafka / RocketMQ 监听适配器和业务消费者通过它获得上下文还原与幂等去重。
     *
     * <p>开启幂等（默认）但容器中没有 {@link IdempotentRepository} 时，第一次包装消费者就失败（通常在启动阶段），
     * 避免误以为已经去重；只发送不消费的服务不受影响。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public ReliableMessageConsumerFactory reliableMessageConsumerFactory(
            ChaosMqProperties properties,
            ObjectProvider<IdempotentRepository> idempotentRepository,
            Environment environment) {
        ChaosMqProperties.Consumer consumer = properties.getConsumer();
        String appName = environment.getProperty("spring.application.name", "");
        String group = consumer.getGroup().isBlank() ? appName : consumer.getGroup();
        IdempotentRepository repository = consumer.isIdempotentEnabled() ? idempotentRepository.getIfAvailable() : null;
        return new ReliableMessageConsumerFactory(repository, consumer.isIdempotentEnabled(), group, appName,
                consumer.getIdempotentTtl(), consumer.getProcessingTtl());
    }

    /**
     * Kafka 发布器装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({KafkaTemplate.class, KafkaMessagePublisher.class})
    static class KafkaPublisherConfiguration {

        /**
         * 存在 KafkaTemplate 时注册 Kafka 消息发布器。
         */
        @Bean
        @ConditionalOnBean(KafkaTemplate.class)
        @ConditionalOnMissingBean(MessagePublisher.class)
        public MessagePublisher kafkaMessagePublisher(KafkaTemplate<String, Object> kafkaTemplate, ChaosMqProperties properties) {
            return new KafkaMessagePublisher(kafkaTemplate, properties.getPublisher().getSendTimeout());
        }
    }

    /**
     * Kafka 消费端自动织入与重试/DLT 错误处理器装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            ConcurrentKafkaListenerContainerFactory.class,
            RecordInterceptor.class,
            CommonErrorHandler.class,
            ChaosKafkaRecordInterceptor.class
    })
    static class KafkaConsumerConfiguration {

        @Bean
        @ConditionalOnMissingBean(RecordInterceptor.class)
        @ConditionalOnProperty(prefix = "chaos.mq.consumer", name = "kafka-auto-wrap", havingValue = "true",
                matchIfMissing = true)
        public ChaosKafkaRecordInterceptor<Object, Object> chaosKafkaRecordInterceptor(
                ChaosMqProperties properties,
                ObjectProvider<IdempotentRepository> idempotentRepository,
                Environment environment) {
            ChaosMqProperties.Consumer consumer = properties.getConsumer();
            String appName = environment.getProperty("spring.application.name", "");
            String group = consumer.getGroup().isBlank() ? appName : consumer.getGroup();
            IdempotentRepository repository = consumer.isIdempotentEnabled() ? idempotentRepository.getIfAvailable() : null;
            return new ChaosKafkaRecordInterceptor<>(
                    repository,
                    consumer.isIdempotentEnabled(),
                    group,
                    appName,
                    consumer.getIdempotentTtl(),
                    consumer.getProcessingTtl());
        }

        @Bean
        @ConditionalOnMissingBean(CommonErrorHandler.class)
        @ConditionalOnProperty(prefix = "chaos.mq.consumer.kafka-error-handler", name = "enabled", havingValue = "true")
        public CommonErrorHandler chaosKafkaCommonErrorHandler(
                ChaosMqProperties properties,
                ObjectProvider<KafkaOperations<?, ?>> kafkaOperationsProvider) {
            ChaosMqProperties.KafkaErrorHandler errorHandler = properties.getConsumer().getKafkaErrorHandler();
            return ChaosKafkaErrorHandlers.create(
                    kafkaOperationsProvider.getIfAvailable(),
                    errorHandler.getMaxRetries(),
                    errorHandler.getBackoffInterval(),
                    errorHandler.isDeadLetterEnabled(),
                    errorHandler.getDeadLetterSuffix());
        }

        /**
         * 未启用框架重试与死信时的默认错误处理器，由 Spring Boot 配置到监听容器工厂。
         *
         * <p>Spring Kafka 默认立即重试 9 次后跳过消息，会丢弃仍被崩溃实例占用的消息。
         * 使用 Kafka 事务时由 {@code AfterRollbackProcessor} 处理失败，不注册本处理器。</p>
         *
         * <p>{@code DefaultErrorHandler} 依赖 spring-retry 的异常分类器；应用排除该依赖（例如只发送不消费）时不注册，
         * 避免影响启动。</p>
         */
        @Bean
        @ConditionalOnClass(name = "org.springframework.classify.BinaryExceptionClassifier")
        @ConditionalOnMissingBean({CommonErrorHandler.class, KafkaAwareTransactionManager.class})
        @ConditionalOnProperty(prefix = "chaos.mq.consumer.kafka-error-handler", name = "enabled",
                havingValue = "false", matchIfMissing = true)
        public CommonErrorHandler chaosKafkaDefaultErrorHandler() {
            return ChaosKafkaErrorHandlers.createDefault();
        }

        @Bean
        public static BeanPostProcessor chaosKafkaContainerFactoryPostProcessor(
                ObjectProvider<ChaosKafkaRecordInterceptor<Object, Object>> interceptorProvider,
                ObjectProvider<CommonErrorHandler> errorHandlerProvider,
                ObjectProvider<ChaosMqProperties> propertiesProvider) {
            return new KafkaContainerFactoryPostProcessor(
                    interceptorProvider::getIfAvailable,
                    () -> {
                        ChaosMqProperties props = propertiesProvider.getIfAvailable();
                        if (props != null && props.getConsumer().getKafkaErrorHandler().isEnabled()) {
                            return errorHandlerProvider.getIfAvailable();
                        }
                        return null;
                    });
        }
    }

    /**
     * Kafka 死信重放端点。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.kafka.core.ConsumerFactory",
            "org.springframework.boot.actuate.endpoint.annotation.Endpoint",
            "com.chaos.mq.kafka.KafkaDeadLetterEndpoint"
    })
    @ConditionalOnProperty(prefix = "chaos.mq.consumer.kafka-error-handler", name = "replay-endpoint-enabled",
            havingValue = "true")
    static class KafkaDeadLetterReplayConfiguration {

        /**
         * 复用应用的连接与安全配置，改用字节序列化和独立消费组，避免影响业务消费位移。
         */
        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean({ConsumerFactory.class, ProducerFactory.class})
        KafkaDeadLetterReplayer kafkaDeadLetterReplayer(
                ConsumerFactory<?, ?> consumerFactory,
                ProducerFactory<?, ?> producerFactory,
                ChaosMqProperties properties,
                Environment environment) {
            ChaosMqProperties.Consumer consumer = properties.getConsumer();
            String group = consumer.getGroup().isBlank()
                    ? environment.getProperty("spring.application.name", "chaos")
                    : consumer.getGroup();
            Map<String, Object> consumerConfig = new HashMap<>(consumerFactory.getConfigurationProperties());
            consumerConfig.put(ConsumerConfig.GROUP_ID_CONFIG, group + "-dlt-replay");
            consumerConfig.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
            consumerConfig.remove(ConsumerConfig.GROUP_INSTANCE_ID_CONFIG);
            Map<String, Object> producerConfig = new HashMap<>(producerFactory.getConfigurationProperties());
            producerConfig.put(ProducerConfig.ACKS_CONFIG, "all");
            producerConfig.remove(ProducerConfig.TRANSACTIONAL_ID_CONFIG);
            return new KafkaDeadLetterReplayer(
                    () -> new KafkaConsumer<>(
                            consumerConfig, new ByteArrayDeserializer(), new ByteArrayDeserializer()),
                    () -> new KafkaProducer<>(producerConfig, new ByteArraySerializer(), new ByteArraySerializer()),
                    consumer.getKafkaErrorHandler().getDeadLetterSuffix());
        }

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnBean(KafkaDeadLetterReplayer.class)
        KafkaDeadLetterEndpoint kafkaDeadLetterEndpoint(KafkaDeadLetterReplayer replayer) {
            return new KafkaDeadLetterEndpoint(replayer);
        }
    }

    /**
     * RocketMQ 消费端自动织入。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.apache.rocketmq.spring.support.DefaultRocketMQListenerContainer",
            "com.chaos.mq.rocketmq.RocketMqListenerContainerPostProcessor"
    })
    @ConditionalOnProperty(prefix = "chaos.mq.consumer", name = "rocketmq-auto-wrap", havingValue = "true",
            matchIfMissing = true)
    static class RocketMqConsumerConfiguration {

        /**
         * 包装监听容器；要求幂等但没有幂等存储时，在创建第一个监听容器时失败，只发送不消费的服务不受影响。
         */
        @Bean
        static BeanPostProcessor chaosRocketMqListenerContainerPostProcessor(
                ObjectProvider<ReliableMessageConsumerFactory> factory) {
            return new RocketMqListenerContainerPostProcessor(() -> {
                ReliableMessageConsumerFactory resolved = factory.getObject();
                resolved.wrap(message -> { });
                return resolved;
            });
        }
    }

    /**
     * RocketMQ 发布器装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({RocketMQTemplate.class, RocketMqMessagePublisher.class})
    static class RocketMqPublisherConfiguration {

        /**
         * 存在 RocketMQTemplate 时注册 RocketMQ 消息发布器。
         */
        @Bean
        @ConditionalOnBean(RocketMQTemplate.class)
        @ConditionalOnMissingBean(MessagePublisher.class)
        public MessagePublisher rocketMqMessagePublisher(RocketMQTemplate rocketMQTemplate, ChaosMqProperties properties) {
            return new RocketMqMessagePublisher(rocketMQTemplate, properties.getPublisher().getSendTimeout());
        }
    }

    /**
     * JDBC outbox 装配。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, JdbcOutboxMessageRepository.class, ObjectMapper.class})
    @ConditionalOnProperty(prefix = "chaos.mq.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class JdbcOutboxConfiguration {

        /**
         * 存在 JdbcOperations 时注册 JDBC outbox 仓储。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean
        public OutboxMessageRepository outboxMessageRepository(
                JdbcOperations jdbcOperations,
                ObjectProvider<ObjectMapper> objectMapper,
                ChaosMqProperties properties) {
            return new JdbcOutboxMessageRepository(
                    jdbcOperations,
                    objectMapper.getIfAvailable(ObjectMapper::new),
                    properties.getOutbox().getTableName());
        }

        /**
         * 启动时检查 outbox 表，缺表时输出带建表脚本路径的 WARN（不阻断启动，数据库恢复后派发器会继续工作）。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnProperty(prefix = "chaos.diagnostics.outbox-schema-check", name = "enabled", havingValue = "true",
                matchIfMissing = true)
        public SmartInitializingSingleton chaosOutboxSchemaVerifier(
                JdbcOperations jdbcOperations,
                ObjectProvider<OutboxMessageRepository> repository,
                ChaosMqProperties properties) {
            return () -> {
                // 只检查框架自带的 JDBC 仓储；业务自定义仓储的存储由业务自己负责。
                if (!(repository.getIfAvailable() instanceof JdbcOutboxMessageRepository)) {
                    return;
                }
                OutboxSchemaVerifier.verify(jdbcOperations, properties.getOutbox().getTableName())
                        .ifPresent(diagnostic -> LOGGER.warn("\n{}", diagnostic.format()));
            };
        }
    }
}
