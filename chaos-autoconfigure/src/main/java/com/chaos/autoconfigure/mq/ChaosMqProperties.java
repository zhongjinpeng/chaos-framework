package com.chaos.autoconfigure.mq;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * MQ 自动装配配置属性。
 *
 * @author Michael
 * @since 1.0.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.mq")
public class ChaosMqProperties {

    /**
     * MQ 发布器配置。
     */
    @Valid
    @NotNull(message = "chaos.mq.publisher must not be null")
    private Publisher publisher = new Publisher();

    /**
     * JDBC outbox 配置。
     */
    @Valid
    @NotNull(message = "chaos.mq.outbox must not be null")
    private Outbox outbox = new Outbox();

    /**
     * 消费端配置。
     */
    @Valid
    @NotNull(message = "chaos.mq.consumer must not be null")
    private Consumer consumer = new Consumer();

    /**
     * 上下文消息头（租户、用户）签名配置。
     */
    @Valid
    @NotNull(message = "chaos.mq.context-signature must not be null")
    private ContextSignature contextSignature = new ContextSignature();

    public ContextSignature getContextSignature() {
        return contextSignature;
    }

    public void setContextSignature(ContextSignature contextSignature) {
        this.contextSignature = contextSignature == null ? new ContextSignature() : contextSignature;
    }

    public Publisher getPublisher() {
        return publisher;
    }

    public void setPublisher(Publisher publisher) {
        this.publisher = publisher == null ? new Publisher() : publisher;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    public void setOutbox(Outbox outbox) {
        this.outbox = outbox == null ? new Outbox() : outbox;
    }

    public Consumer getConsumer() {
        return consumer;
    }

    public void setConsumer(Consumer consumer) {
        this.consumer = consumer == null ? new Consumer() : consumer;
    }

    /**
     * 消费端配置，作用于 {@code ReliableMessageConsumerFactory} 包装出的所有消费者。
     */
    public static class Consumer {

        /**
         * 消费组，参与幂等键。为空时使用 {@code spring.application.name}；多个服务消费同一 topic 时必须不同。
         */
        private String group = "";

        /**
         * 是否按 consumerGroup + topic + messageId 做消费幂等。开启时容器中必须有 IdempotentRepository。
         */
        private boolean idempotentEnabled = true;

        /**
         * 消费完成标记的保留时长，即幂等窗口。应大于 MQ 最长重投间隔。
         */
        @NotNull(message = "chaos.mq.consumer.idempotent-ttl must not be null")
        private Duration idempotentTtl = Duration.ofDays(1);

        /**
         * 处理中标记的保留时长，应大于单条消息最长处理耗时；进程崩溃后到期即可重新消费。
         */
        @NotNull(message = "chaos.mq.consumer.processing-ttl must not be null")
        private Duration processingTtl = Duration.ofMinutes(5);

        /**
         * 是否自动为 Spring Kafka 监听容器工厂织入上下文还原与消费幂等拦截器。
         */
        private boolean kafkaAutoWrap = true;

        /**
         * 是否自动为 RocketMQ 监听容器织入上下文还原与消费幂等。
         */
        private boolean rocketmqAutoWrap = true;

        /**
         * 是否允许把消息头中的租户、用户还原到消费线程的请求上下文（驱动 MyBatis 租户改写与数据权限）。
         * 消息头可被任何能向 topic 投递消息的一方伪造，因此开启后也只还原受信消息：上下文签名有效
         * （chaos.mq.context-signature.secret），或 topic 列入 trusted-topics。trace 与灰度标签不受影响。
         */
        private boolean trustContextHeaders = true;

        /**
         * 无签名消息允许还原租户、用户消息头的 topic 白名单，以 * 结尾的条目按前缀匹配（如 order.*），单独的 * 表示全部
         * topic。为空表示不信任任何 topic（4.4.0 起；此前为空表示全部受信），此时只有签名有效的消息才还原。
         */
        private List<String> trustedTopics = new ArrayList<>();

        /**
         * Kafka 消费端重试与死信队列（DLT）错误处理器配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.consumer.kafka-error-handler must not be null")
        private KafkaErrorHandler kafkaErrorHandler = new KafkaErrorHandler();

        /**
         * RocketMQ 消费死信（%DLQ%消费组）查看与重放配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.consumer.rocketmq-dead-letter must not be null")
        private RocketmqDeadLetter rocketmqDeadLetter = new RocketmqDeadLetter();

        /**
         * 消费端 Inbox（去重记录与业务数据同事务提交）配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.consumer.inbox must not be null")
        private Inbox inbox = new Inbox();

        public Inbox getInbox() {
            return inbox;
        }

        public void setInbox(Inbox inbox) {
            this.inbox = inbox == null ? new Inbox() : inbox;
        }

        public String getGroup() {
            return group;
        }

        public void setGroup(String group) {
            this.group = group == null ? "" : group;
        }

        public boolean isIdempotentEnabled() {
            return idempotentEnabled;
        }

        public void setIdempotentEnabled(boolean idempotentEnabled) {
            this.idempotentEnabled = idempotentEnabled;
        }

        public Duration getIdempotentTtl() {
            return idempotentTtl;
        }

        public void setIdempotentTtl(Duration idempotentTtl) {
            this.idempotentTtl = idempotentTtl;
        }

        public Duration getProcessingTtl() {
            return processingTtl;
        }

        public void setProcessingTtl(Duration processingTtl) {
            this.processingTtl = processingTtl;
        }

        public boolean isKafkaAutoWrap() {
            return kafkaAutoWrap;
        }

        public void setKafkaAutoWrap(boolean kafkaAutoWrap) {
            this.kafkaAutoWrap = kafkaAutoWrap;
        }

        public boolean isRocketmqAutoWrap() {
            return rocketmqAutoWrap;
        }

        public void setRocketmqAutoWrap(boolean rocketmqAutoWrap) {
            this.rocketmqAutoWrap = rocketmqAutoWrap;
        }

        public boolean isTrustContextHeaders() {
            return trustContextHeaders;
        }

        public void setTrustContextHeaders(boolean trustContextHeaders) {
            this.trustContextHeaders = trustContextHeaders;
        }

        public List<String> getTrustedTopics() {
            return trustedTopics;
        }

        public void setTrustedTopics(List<String> trustedTopics) {
            this.trustedTopics = trustedTopics == null ? new ArrayList<>() : trustedTopics;
        }

        public KafkaErrorHandler getKafkaErrorHandler() {
            return kafkaErrorHandler;
        }

        public RocketmqDeadLetter getRocketmqDeadLetter() {
            return rocketmqDeadLetter;
        }

        public void setRocketmqDeadLetter(RocketmqDeadLetter rocketmqDeadLetter) {
            this.rocketmqDeadLetter = rocketmqDeadLetter == null ? new RocketmqDeadLetter() : rocketmqDeadLetter;
        }

        public void setKafkaErrorHandler(KafkaErrorHandler kafkaErrorHandler) {
            this.kafkaErrorHandler = kafkaErrorHandler == null ? new KafkaErrorHandler() : kafkaErrorHandler;
        }
    }

    /**
     * 消费端 Inbox 配置。
     */
    public static class Inbox {

        /**
         * 是否用 Inbox 表做消费去重：去重记录与业务数据在同一数据库事务提交，替代 Redis 幂等标记。
         * 作用于经 ReliableMessageConsumerFactory 包装的消费者（含自动织入的 RocketMQ 监听器）；
         * 普通 @KafkaListener 方法需在方法内调用 InboxTemplate#executeOnce。
         */
        private boolean enabled = false;

        /**
         * inbox 表名，必须与业务表在同一数据源，只允许普通标识符（可带 schema 前缀）。
         */
        @NotBlank(message = "chaos.mq.consumer.inbox.table-name must not be blank")
        private String tableName = "chaos_mq_inbox";

        /**
         * 去重记录保留时长，应大于 MQ 最长重投间隔与人工重放死信的时间窗；超过后同一消息再次投递会重新执行。
         */
        @NotNull(message = "chaos.mq.consumer.inbox.retention must not be null")
        private Duration retention = Duration.ofDays(30);

        /**
         * 清理过期记录的间隔。
         */
        @NotNull(message = "chaos.mq.consumer.inbox.cleanup-interval must not be null")
        private Duration cleanupInterval = Duration.ofHours(1);

        /**
         * 每批清理条数。
         */
        @Min(value = 1, message = "chaos.mq.consumer.inbox.cleanup-batch-size must be greater than 0")
        private int cleanupBatchSize = 500;

        @AssertTrue(message = "chaos.mq.consumer.inbox.retention and cleanup-interval must be positive")
        boolean isDurationsPositive() {
            return retention == null || cleanupInterval == null
                    || retention.isPositive() && cleanupInterval.isPositive();
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public Duration getRetention() {
            return retention;
        }

        public void setRetention(Duration retention) {
            this.retention = retention;
        }

        public Duration getCleanupInterval() {
            return cleanupInterval;
        }

        public void setCleanupInterval(Duration cleanupInterval) {
            this.cleanupInterval = cleanupInterval;
        }

        public int getCleanupBatchSize() {
            return cleanupBatchSize;
        }

        public void setCleanupBatchSize(int cleanupBatchSize) {
            this.cleanupBatchSize = cleanupBatchSize;
        }
    }

    /**
     * Kafka 消费端重试与死信队列（DLT）错误处理器配置。
     */
    public static class KafkaErrorHandler {

        /**
         * 是否启用框架提供的 Kafka 消费重试与死信错误处理器。
         */
        private boolean enabled = false;

        /**
         * 消费失败最大重试次数（不含首次执行）。
         */
        @Min(value = 0, message = "chaos.mq.consumer.kafka-error-handler.max-retries must not be negative")
        private long maxRetries = 3L;

        /**
         * 重试固定退避间隔。
         */
        @NotNull(message = "chaos.mq.consumer.kafka-error-handler.backoff-interval must not be null")
        private Duration backoffInterval = Duration.ofSeconds(2);

        /**
         * 重试耗尽后是否转发至死信 Topic。
         */
        private boolean deadLetterEnabled = true;

        /**
         * 死信 Topic 后缀。
         */
        @NotBlank(message = "chaos.mq.consumer.kafka-error-handler.dead-letter-suffix must not be blank")
        private String deadLetterSuffix = ".DLT";

        /**
         * 是否启用死信查询与重放端点 {@code chaosMqKafkaDlt}，默认关闭，只应在内部管理端口暴露。
         */
        private boolean replayEndpointEnabled = false;

        public boolean isReplayEndpointEnabled() {
            return replayEndpointEnabled;
        }

        public void setReplayEndpointEnabled(boolean replayEndpointEnabled) {
            this.replayEndpointEnabled = replayEndpointEnabled;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getMaxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(long maxRetries) {
            this.maxRetries = maxRetries;
        }

        public Duration getBackoffInterval() {
            return backoffInterval;
        }

        public void setBackoffInterval(Duration backoffInterval) {
            this.backoffInterval = backoffInterval;
        }

        public boolean isDeadLetterEnabled() {
            return deadLetterEnabled;
        }

        public void setDeadLetterEnabled(boolean deadLetterEnabled) {
            this.deadLetterEnabled = deadLetterEnabled;
        }

        public String getDeadLetterSuffix() {
            return deadLetterSuffix;
        }

        public void setDeadLetterSuffix(String deadLetterSuffix) {
            this.deadLetterSuffix = deadLetterSuffix == null || deadLetterSuffix.isBlank() ? ".DLT" : deadLetterSuffix;
        }
    }

    /**
     * MQ 发布器配置。
     */
    public static class Publisher {

        /**
         * 等待 broker 确认的超时时间。超时视为发送失败，由 outbox 重试。
         */
        @NotNull(message = "chaos.mq.publisher.send-timeout must not be null")
        private Duration sendTimeout = Duration.ofSeconds(10);

        public Duration getSendTimeout() {
            return sendTimeout;
        }

        public void setSendTimeout(Duration sendTimeout) {
            this.sendTimeout = sendTimeout;
        }
    }

    /**
     * outbox 配置。
     */
    public static class Outbox {

        /**
         * 是否启用 JDBC outbox 自动装配。
         */
        private boolean enabled = true;

        /**
         * outbox 表名，只允许普通标识符（可带 schema 前缀）。
         */
        @NotBlank(message = "chaos.mq.outbox.table-name must not be blank")
        private String tableName = "chaos_mq_outbox";

        /**
         * SENDING 状态超过该时间后允许其他实例重新抢占派发，应明显大于 send-timeout。
         */
        @NotNull(message = "chaos.mq.outbox.claim-timeout must not be null")
        private Duration claimTimeout = Duration.ofMinutes(5);

        /**
         * 抢占到期消息的方式：auto 在存在管理 outbox 数据源的事务管理器且数据库为 PostgreSQL 9.5+ 时使用
         * FOR UPDATE SKIP LOCKED，否则使用条件 UPDATE；skip-locked 强制使用（没有匹配的事务管理器时启动失败）；
         * conditional-update 始终使用条件 UPDATE。MySQL/MariaDB 不会被 auto 选中：抢占查询同时匹配待发送与超时的
         * SENDING 消息并按 next_retry_at、created_at 排序，无法按索引顺序读取，InnoDB 会锁住所有匹配行（REPEATABLE READ
         * 下含间隙锁）直到事务提交，阻塞其他实例、结果回写和业务插入；在 MySQL 上显式配置 skip-locked 前请评估锁范围。
         */
        @NotNull(message = "chaos.mq.outbox.claim-strategy must not be null")
        private ClaimStrategy claimStrategy = ClaimStrategy.AUTO;

        /**
         * outbox 表存在 ordering_key 列时，是否按顺序键（消息头 chaos-ordering-key）严格顺序派发：
         * 同键存在更早的未结束消息（PENDING/RETRYING/SENDING）时，后面的消息不会被派发；进入死信的消息不再阻塞。
         * 表中没有该列时此开关无效果。
         */
        private boolean strictOrdering = true;

        /**
         * 允许按消息头 chaos-payload-type 把 outbox 载荷还原成对象的包前缀（含子包），如 com.acme.order。
         * 为空表示不限制（兼容默认）；配置后其余类型的载荷原样透传 JSON，不实例化类。JDK 的集合、字符串、数字和时间类型始终允许。
         */
        private List<String> trustedPayloadPackages = new ArrayList<>();

        /**
         * 派发器配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.outbox.dispatcher must not be null")
        private Dispatcher dispatcher = new Dispatcher();

        /**
         * 已发送消息清理配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.outbox.cleanup must not be null")
        private Cleanup cleanup = new Cleanup();

        /**
         * 积压健康检查配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.outbox.health must not be null")
        private Health health = new Health();

        /**
         * Outbox 死信运维 Actuator 端点配置。
         */
        @Valid
        @NotNull(message = "chaos.mq.outbox.ops-endpoint must not be null")
        private OpsEndpoint opsEndpoint = new OpsEndpoint();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTableName() {
            return tableName;
        }

        public void setTableName(String tableName) {
            this.tableName = tableName;
        }

        public Duration getClaimTimeout() {
            return claimTimeout;
        }

        public void setClaimTimeout(Duration claimTimeout) {
            this.claimTimeout = claimTimeout;
        }

        public ClaimStrategy getClaimStrategy() {
            return claimStrategy;
        }

        public void setClaimStrategy(ClaimStrategy claimStrategy) {
            this.claimStrategy = claimStrategy;
        }

        public boolean isStrictOrdering() {
            return strictOrdering;
        }

        public void setStrictOrdering(boolean strictOrdering) {
            this.strictOrdering = strictOrdering;
        }

        public List<String> getTrustedPayloadPackages() {
            return trustedPayloadPackages;
        }

        public void setTrustedPayloadPackages(List<String> trustedPayloadPackages) {
            this.trustedPayloadPackages = trustedPayloadPackages == null ? new ArrayList<>() : trustedPayloadPackages;
        }

        public Dispatcher getDispatcher() {
            return dispatcher;
        }

        public void setDispatcher(Dispatcher dispatcher) {
            this.dispatcher = dispatcher == null ? new Dispatcher() : dispatcher;
        }

        public Cleanup getCleanup() {
            return cleanup;
        }

        public void setCleanup(Cleanup cleanup) {
            this.cleanup = cleanup == null ? new Cleanup() : cleanup;
        }

        public Health getHealth() {
            return health;
        }

        public void setHealth(Health health) {
            this.health = health == null ? new Health() : health;
        }

        public OpsEndpoint getOpsEndpoint() {
            return opsEndpoint;
        }

        public void setOpsEndpoint(OpsEndpoint opsEndpoint) {
            this.opsEndpoint = opsEndpoint == null ? new OpsEndpoint() : opsEndpoint;
        }
    }

    /**
     * Outbox 死信查询/重放/清理运维端点配置。
     */
    public static class OpsEndpoint {

        /**
         * 是否启用 {@code chaosMqOutboxOps} Actuator 运维端点（默认关闭）。
         */
        private boolean enabled = false;

        /**
         * 运维端点清理死信时允许的最小保留期，请求的保留期小于该值时返回 400，避免一次调用删除全部死信。
         */
        @NotNull(message = "chaos.mq.outbox.ops-endpoint.min-retention must not be null")
        private Duration minRetention = Duration.ofHours(1);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getMinRetention() {
            return minRetention;
        }

        public void setMinRetention(Duration minRetention) {
            this.minRetention = minRetention;
        }
    }

    /**
     * RocketMQ 消费死信查看与重放配置。
     */
    public static class RocketmqDeadLetter {

        /**
         * 是否启用死信查看与重放端点 {@code chaosMqRocketDlq}，默认关闭，只应在内部管理端口暴露。
         */
        private boolean replayEndpointEnabled = false;

        /**
         * 保存重放进度的消费组，不能与业务消费组相同；为空时使用 应用名-dlq-replay。
         */
        private String replayGroup = "";

        public boolean isReplayEndpointEnabled() {
            return replayEndpointEnabled;
        }

        public void setReplayEndpointEnabled(boolean replayEndpointEnabled) {
            this.replayEndpointEnabled = replayEndpointEnabled;
        }

        public String getReplayGroup() {
            return replayGroup;
        }

        public void setReplayGroup(String replayGroup) {
            this.replayGroup = replayGroup == null ? "" : replayGroup;
        }
    }

    /**
     * 上下文消息头签名配置：发布端对消息头里的租户、用户做 HMAC-SHA256 签名，消费端验签通过才还原。
     */
    public static class ContextSignature {

        /**
         * 签名密钥，至少 32 字节，收发同一消息的所有服务必须一致。配置后发布端自动签名、消费端自动验签；
         * 为空时不签名也不验签，消费端只按 chaos.mq.consumer.trusted-topics 判定。应通过环境变量或密钥管理服务注入。
         */
        private String secret;

        /**
         * 仅用于验签的历史密钥，密钥轮换期间保留旧密钥，待在途消息消费完后移除。
         */
        private List<String> previousSecrets = new ArrayList<>();

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public List<String> getPreviousSecrets() {
            return previousSecrets;
        }

        public void setPreviousSecrets(List<String> previousSecrets) {
            this.previousSecrets = previousSecrets == null ? new ArrayList<>() : previousSecrets;
        }
    }

    /**
     * outbox 派发器配置。
     */
    public static class Dispatcher {

        /**
         * 是否自动运行派发器。需要同时存在 outbox 仓储和真实 MessagePublisher（Kafka/RocketMQ/自定义）。
         */
        private boolean enabled = true;

        /**
         * 应用启动后首次派发延迟。
         */
        @NotNull(message = "chaos.mq.outbox.dispatcher.initial-delay must not be null")
        private Duration initialDelay = Duration.ofSeconds(10);

        /**
         * 两轮派发之间的间隔。
         */
        @NotNull(message = "chaos.mq.outbox.dispatcher.interval must not be null")
        private Duration interval = Duration.ofSeconds(1);

        /**
         * 每轮抢占的消息条数。
         */
        @Min(value = 1, message = "chaos.mq.outbox.dispatcher.batch-size must be greater than 0")
        private int batchSize = 100;

        /**
         * 批内并发发送数，1 表示逐条发送。带相同顺序键（消息头 chaos-ordering-key）的消息始终按序发送；
         * 没有顺序键的消息并发后不再保证按写入顺序到达。大于 1 时自定义 MessagePublisher 与 DeadLetterMessageHandler
         * 必须线程安全，且每个并发发送会占用一个数据库连接回写状态，应小于连接池大小。
         */
        @Min(value = 1, message = "chaos.mq.outbox.dispatcher.concurrency must be greater than 0")
        @Max(value = 256, message = "chaos.mq.outbox.dispatcher.concurrency must not be greater than 256")
        private int concurrency = 1;

        /**
         * 最大重试次数，超过后进入死信。
         */
        @Min(value = 0, message = "chaos.mq.outbox.dispatcher.max-retry-times must not be negative")
        private int maxRetryTimes = 10;

        /**
         * 重试退避策略：{@code fixed} 固定间隔；{@code exponential} 从 {@code retry-backoff} 起按倍数递增并带随机抖动。
         */
        @NotNull(message = "chaos.mq.outbox.dispatcher.retry-strategy must not be null")
        private RetryStrategy retryStrategy = RetryStrategy.FIXED;

        /**
         * 固定重试间隔；{@code exponential} 策略下为首次重试间隔。
         */
        @NotNull(message = "chaos.mq.outbox.dispatcher.retry-backoff must not be null")
        private Duration retryBackoff = Duration.ofSeconds(30);

        /**
         * {@code exponential} 策略的最大重试间隔，不能小于 {@code retry-backoff}。
         */
        @NotNull(message = "chaos.mq.outbox.dispatcher.retry-max-backoff must not be null")
        private Duration retryMaxBackoff = Duration.ofMinutes(30);

        /**
         * {@code exponential} 策略每次失败后的间隔倍数。
         */
        @DecimalMin(value = "1.0", message = "chaos.mq.outbox.dispatcher.retry-multiplier must be at least 1.0")
        private double retryMultiplier = 2.0;

        public RetryStrategy getRetryStrategy() {
            return retryStrategy;
        }

        public void setRetryStrategy(RetryStrategy retryStrategy) {
            this.retryStrategy = retryStrategy;
        }

        public Duration getRetryMaxBackoff() {
            return retryMaxBackoff;
        }

        public void setRetryMaxBackoff(Duration retryMaxBackoff) {
            this.retryMaxBackoff = retryMaxBackoff;
        }

        public double getRetryMultiplier() {
            return retryMultiplier;
        }

        public void setRetryMultiplier(double retryMultiplier) {
            this.retryMultiplier = retryMultiplier;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getInitialDelay() {
            return initialDelay;
        }

        public void setInitialDelay(Duration initialDelay) {
            this.initialDelay = initialDelay;
        }

        public Duration getInterval() {
            return interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getConcurrency() {
            return concurrency;
        }

        public void setConcurrency(int concurrency) {
            this.concurrency = concurrency;
        }

        public int getMaxRetryTimes() {
            return maxRetryTimes;
        }

        public void setMaxRetryTimes(int maxRetryTimes) {
            this.maxRetryTimes = maxRetryTimes;
        }

        public Duration getRetryBackoff() {
            return retryBackoff;
        }

        public void setRetryBackoff(Duration retryBackoff) {
            this.retryBackoff = retryBackoff;
        }
    }

    /**
     * 已发送消息清理配置。
     */
    /**
     * outbox 积压健康检查配置。
     *
     * <p>派发器卡住时消息会不断堆积，但此前 {@code /actuator/health} 依然是 UP，
     * 滚动发布和扩缩容都会照常放行。超过阈值时健康检查转为 DOWN。</p>
     */
    public static class Health {

        /**
         * 是否注册 outbox 健康指示器。
         */
        private boolean enabled = true;

        /**
         * 待派发条数告警阈值，超过则判定为不健康。
         */
        @Min(value = 1, message = "chaos.mq.outbox.health.pending-threshold must be positive")
        private long pendingThreshold = 10_000L;

        /**
         * 死信条数告警阈值，超过则判定为不健康。
         */
        @Min(value = 1, message = "chaos.mq.outbox.health.dead-letter-threshold must be positive")
        private long deadLetterThreshold = 100L;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getPendingThreshold() {
            return pendingThreshold;
        }

        public void setPendingThreshold(long pendingThreshold) {
            this.pendingThreshold = pendingThreshold;
        }

        public long getDeadLetterThreshold() {
            return deadLetterThreshold;
        }

        public void setDeadLetterThreshold(long deadLetterThreshold) {
            this.deadLetterThreshold = deadLetterThreshold;
        }
    }

    public static class Cleanup {

        /**
         * 是否定期删除已发送消息，避免 outbox 表无限增长。
         */
        private boolean enabled = true;

        /**
         * 已发送消息保留时长。
         */
        @NotNull(message = "chaos.mq.outbox.cleanup.retention must not be null")
        private Duration retention = Duration.ofDays(7);

        /**
         * 清理间隔。
         */
        @NotNull(message = "chaos.mq.outbox.cleanup.interval must not be null")
        private Duration interval = Duration.ofHours(1);

        /**
         * 每批删除条数。
         */
        @Min(value = 1, message = "chaos.mq.outbox.cleanup.batch-size must be greater than 0")
        private int batchSize = 500;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Duration getRetention() {
            return retention;
        }

        public void setRetention(Duration retention) {
            this.retention = retention;
        }

        public Duration getInterval() {
            return interval;
        }

        public void setInterval(Duration interval) {
            this.interval = interval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    /**
     * Outbox 抢占到期消息的方式。
     */
    public enum ClaimStrategy {
        /** PostgreSQL 且存在管理 outbox 数据源的事务管理器时使用 SKIP LOCKED，否则条件 UPDATE。 */
        AUTO,
        /** 短事务内 SELECT ... FOR UPDATE SKIP LOCKED 后更新。 */
        SKIP_LOCKED,
        /** 无锁查询候选后按状态条件 UPDATE。 */
        CONDITIONAL_UPDATE
    }

    /**
     * Outbox 派发重试退避策略。
     */
    public enum RetryStrategy {
        /** 固定间隔。 */
        FIXED,
        /** 带上限与随机抖动的指数退避。 */
        EXPONENTIAL
    }
}
