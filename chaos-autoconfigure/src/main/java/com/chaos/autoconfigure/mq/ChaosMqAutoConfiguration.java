package com.chaos.autoconfigure.mq;

import com.chaos.autoconfigure.support.PeriodicTaskLifecycle;
import com.chaos.autoconfigure.support.StorageJson;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.lock.DistributedLock;
import com.chaos.core.schedule.PeriodicTask;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.consumer.ContextHeaderTrustPolicy;
import com.chaos.mq.consumer.ReliableMessageConsumerFactory;
import tools.jackson.databind.ObjectMapper;
import com.chaos.mq.MessagePublisher;
import com.chaos.mq.inbox.InboxRepository;
import com.chaos.mq.inbox.InboxTemplate;
import com.chaos.mq.jdbc.InboxSchemaVerifier;
import com.chaos.mq.jdbc.JdbcInboxRepository;
import com.chaos.mq.jdbc.JdbcOutboxMessageRepository;
import com.chaos.mq.jdbc.OutboxClaimStrategy;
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
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.kafka.transaction.KafkaAwareTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.ResourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ReflectionUtils;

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
        "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration",
        "org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
})
@EnableConfigurationProperties(ChaosMqProperties.class)
@ConditionalOnClass(name = "com.chaos.mq.MessagePublisher")
public class ChaosMqAutoConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChaosMqAutoConfiguration.class);

    private static final int MAX_CLEANUP_ROUNDS = 100;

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
            ObjectProvider<InboxTemplate> inbox,
            Environment environment) {
        ChaosMqProperties.Consumer consumer = properties.getConsumer();
        String appName = environment.getProperty("spring.application.name", "");
        String group = consumer.getGroup().isBlank() ? appName : consumer.getGroup();
        IdempotentRepository repository = consumer.isIdempotentEnabled() ? idempotentRepository.getIfAvailable() : null;
        ReliableMessageConsumerFactory factory = new ReliableMessageConsumerFactory(
                repository, consumer.isIdempotentEnabled(), group, appName,
                consumer.getIdempotentTtl(), consumer.getProcessingTtl(),
                ContextHeaderTrustPolicy.of(consumer.isTrustContextHeaders(), consumer.getTrustedTopics()));
        if (!consumer.getInbox().isEnabled()) {
            return factory;
        }
        InboxTemplate template = inbox.getIfAvailable();
        if (template == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "MQ 消费 Inbox 已开启，但容器中没有 InboxTemplate",
                    "chaos.mq.consumer.inbox.enabled=true 需要 JdbcTemplate 和管理同一数据源的事务管理器",
                    "引入 spring-boot-starter-jdbc 或 MyBatis starter 并配置数据源；不使用时设置 chaos.mq.consumer.inbox.enabled=false"));
        }
        return factory.withInbox(template);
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
            // 开启 Inbox 后去重以数据库登记为准：拦截器有幂等存储时仍先拦一道重复投递，没有时不再要求。
            return new ChaosKafkaRecordInterceptor<>(
                    repository,
                    consumer.isIdempotentEnabled() && !consumer.getInbox().isEnabled(),
                    group,
                    appName,
                    consumer.getIdempotentTtl(),
                    consumer.getProcessingTtl(),
                    ContextHeaderTrustPolicy.of(consumer.isTrustContextHeaders(), consumer.getTrustedTopics()));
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
    @ConditionalOnClass({JdbcOperations.class, JdbcOutboxMessageRepository.class, ObjectMapper.class,
            PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = "chaos.mq.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class JdbcOutboxConfiguration {

        /**
         * 存在 JdbcOperations 时注册 JDBC outbox 仓储。
         *
         * <p>抢占事务只使用管理 JdbcTemplate 数据源的事务管理器，传播行为为 REQUIRES_NEW，保证 SKIP LOCKED 的行锁
         * 只在一个短事务内持有。找不到时（例如唯一的事务管理器是 KafkaTransactionManager）不使用 SKIP LOCKED，
         * 并在启动时输出一次 WARN。</p>
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean
        public OutboxMessageRepository outboxMessageRepository(
                JdbcOperations jdbcOperations,
                ObjectProvider<ObjectMapper> objectMapper,
                ObjectProvider<PlatformTransactionManager> transactionManagers,
                ChaosMqProperties properties) {
            ChaosMqProperties.Outbox outbox = properties.getOutbox();
            OutboxClaimStrategy strategy = switch (outbox.getClaimStrategy()) {
                case SKIP_LOCKED -> OutboxClaimStrategy.SKIP_LOCKED;
                case CONDITIONAL_UPDATE -> OutboxClaimStrategy.CONDITIONAL_UPDATE;
                case AUTO -> OutboxClaimStrategy.AUTO;
            };
            PlatformTransactionManager transactionManager = strategy == OutboxClaimStrategy.CONDITIONAL_UPDATE
                    ? null
                    : claimTransactionManager(jdbcOperations, transactionManagers);
            if (transactionManager == null && strategy != OutboxClaimStrategy.CONDITIONAL_UPDATE
                    && transactionManagers.orderedStream().findAny().isPresent()) {
                LOGGER.warn("No PlatformTransactionManager manages the outbox DataSource (for example only a "
                        + "KafkaTransactionManager is present), outbox claim will not use FOR UPDATE SKIP LOCKED "
                        + "because its row locks require a JDBC transaction on the same DataSource. Register a "
                        + "DataSourceTransactionManager/JdbcTransactionManager for it, or set "
                        + "chaos.mq.outbox.claim-strategy=conditional-update to silence this warning.");
            }
            TransactionTemplate claimTransactions = null;
            if (transactionManager != null) {
                claimTransactions = new TransactionTemplate(transactionManager);
                claimTransactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            }
            return new JdbcOutboxMessageRepository(
                    jdbcOperations,
                    StorageJson.mapper(objectMapper),
                    outbox.getTableName(),
                    claimTransactions,
                    strategy,
                    outbox.isStrictOrdering());
        }

        /**
         * 选择抢占事务管理器：只接受管理 JdbcTemplate 所用数据源（比较前展开 {@link DelegatingDataSource}，
         * 如 {@code TransactionAwareDataSourceProxy}）的事务管理器，包括 {@code DataSourceTransactionManager}、
         * {@code JdbcTransactionManager} 以及暴露 {@code getDataSource()} 的 JPA / Hibernate 事务管理器。
         *
         * <p>不会退回“唯一的事务管理器”：它可能是 {@code KafkaTransactionManager}，此时 SELECT FOR UPDATE 在自动提交下
         * 执行、行锁立即释放，每次抢占还会开启并提交一个空的 Kafka 事务。</p>
         *
         * @return 匹配的事务管理器，找不到时为 {@code null}
         */
        static PlatformTransactionManager claimTransactionManager(
                JdbcOperations jdbcOperations, ObjectProvider<PlatformTransactionManager> transactionManagers) {
            if (!(jdbcOperations instanceof JdbcTemplate jdbcTemplate) || jdbcTemplate.getDataSource() == null) {
                return null;
            }
            DataSource dataSource = unwrap(jdbcTemplate.getDataSource());
            return transactionManagers.orderedStream()
                    .filter(manager -> dataSource.equals(managedDataSource(manager)))
                    .findFirst()
                    .orElse(null);
        }

        private static DataSource managedDataSource(PlatformTransactionManager manager) {
            if (manager instanceof ResourceTransactionManager resource
                    && resource.getResourceFactory() instanceof DataSource managed) {
                return unwrap(managed);
            }
            // JpaTransactionManager / HibernateTransactionManager 会把 JDBC 连接绑定到它们的 DataSource 上；
            // spring-orm 是可选依赖，按方法名读取，避免引用可选类型。
            Method getter = ReflectionUtils.findMethod(manager.getClass(), "getDataSource");
            if (getter != null && DataSource.class.isAssignableFrom(getter.getReturnType())
                    && getter.getParameterCount() == 0) {
                try {
                    Object managed = getter.invoke(manager);
                    return managed instanceof DataSource source ? unwrap(source) : null;
                } catch (ReflectiveOperationException | RuntimeException ex) {
                    return null;
                }
            }
            return null;
        }

        private static DataSource unwrap(DataSource dataSource) {
            DataSource current = dataSource;
            for (int depth = 0; depth < 10 && current instanceof DelegatingDataSource delegating
                    && delegating.getTargetDataSource() != null; depth++) {
                current = delegating.getTargetDataSource();
            }
            return current;
        }

        /**
         * 启动时检查 outbox 表，缺表时输出带建表脚本路径的 WARN（不阻断启动，数据库恢复后派发器会继续工作）。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnProperty(prefix = "chaos.diagnostics", name = "enabled", havingValue = "true", matchIfMissing = true)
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

    /**
     * 消费端 Inbox 装配：去重记录与业务数据在同一事务提交。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, InboxTemplate.class, PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = "chaos.mq.consumer.inbox", name = "enabled", havingValue = "true")
    static class InboxConfiguration {

        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnMissingBean
        InboxRepository chaosInboxRepository(JdbcOperations jdbcOperations, ChaosMqProperties properties) {
            return new JdbcInboxRepository(jdbcOperations, properties.getConsumer().getInbox().getTableName());
        }

        /**
         * 事务管理器必须管理 Inbox 表所在的数据源，否则登记与业务写入不在同一事务，去重保证不成立，因此直接启动失败。
         */
        @Bean
        @ConditionalOnBean(InboxRepository.class)
        @ConditionalOnMissingBean
        InboxTemplate chaosInboxTemplate(InboxRepository repository, ObjectProvider<JdbcOperations> jdbcOperations,
                ObjectProvider<PlatformTransactionManager> transactionManagers, ObjectProvider<Clock> clock) {
            PlatformTransactionManager transactionManager = JdbcOutboxConfiguration.claimTransactionManager(
                    jdbcOperations.getIfAvailable(), transactionManagers);
            if (transactionManager == null) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "MQ 消费 Inbox 已开启，但没有管理 inbox 数据源的事务管理器",
                        "去重登记必须与业务数据在同一事务提交；KafkaTransactionManager 等不管理该数据源",
                        "注册该数据源的 DataSourceTransactionManager / JdbcTransactionManager / JpaTransactionManager，"
                                + "或自行注册 InboxTemplate"));
            }
            TransactionTemplate transactions = new TransactionTemplate(transactionManager);
            return new InboxTemplate(repository,
                    action -> Boolean.TRUE.equals(transactions.execute(status -> action.getAsBoolean())),
                    clock.getIfAvailable(Clock::systemUTC));
        }

        /**
         * 定时清理过期登记；有分布式锁时同一时刻只有一个实例清理。
         */
        @Bean
        @ConditionalOnBean(InboxRepository.class)
        @ConditionalOnMissingBean(name = "chaosInboxCleanupTask")
        PeriodicTaskLifecycle chaosInboxCleanupTask(InboxRepository repository, ChaosMqProperties properties,
                ObjectProvider<Clock> clockProvider, ObjectProvider<DistributedLock> distributedLock) {
            ChaosMqProperties.Inbox inbox = properties.getConsumer().getInbox();
            Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
            return new PeriodicTaskLifecycle(new PeriodicTask(
                    "mq-inbox-cleanup",
                    inbox.getCleanupInterval(),
                    inbox.getCleanupInterval(),
                    () -> {
                        Instant before = clock.instant().minus(inbox.getRetention());
                        int rounds = 0;
                        while (repository.deleteBefore(before, inbox.getCleanupBatchSize())
                                >= inbox.getCleanupBatchSize() && ++rounds < MAX_CLEANUP_ROUNDS) {
                            if (Thread.currentThread().isInterrupted()) {
                                return;
                            }
                        }
                    },
                    distributedLock.getIfAvailable(),
                    inbox.getCleanupInterval()));
        }

        /**
         * 启动时检查 inbox 表，缺表时输出带建表脚本路径的 WARN。
         */
        @Bean
        @ConditionalOnBean(JdbcOperations.class)
        @ConditionalOnProperty(prefix = "chaos.diagnostics", name = "enabled", havingValue = "true", matchIfMissing = true)
        SmartInitializingSingleton chaosInboxSchemaVerifier(JdbcOperations jdbcOperations,
                ObjectProvider<InboxRepository> repository, ChaosMqProperties properties) {
            return () -> {
                if (repository.getIfAvailable() instanceof JdbcInboxRepository) {
                    InboxSchemaVerifier.verify(jdbcOperations, properties.getConsumer().getInbox().getTableName())
                            .ifPresent(diagnostic -> LOGGER.warn("\n{}", diagnostic.format()));
                }
            };
        }
    }
}
