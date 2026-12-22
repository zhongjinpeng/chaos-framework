package com.chaos.mq.inbox;

import com.chaos.core.annotation.Beta;
import com.chaos.mq.MessageEnvelope;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * 在一个本地事务内完成“登记消息 + 执行业务”，保证业务数据对同一条消息只写入一次。
 *
 * <p>与基于 Redis 的 {@code IdempotentMessageConsumer} 的区别：Redis 标记与业务数据不在同一事务，业务已提交但完成标记
 * 未写入时（进程崩溃、Redis 故障），重投会再次执行业务；Inbox 的登记与业务数据一起提交或一起回滚，没有这个窗口。</p>
 *
 * <p>保证范围只限同一数据源内的写入。业务里的远程调用、发短信、直接发 MQ 不受事务保护，应改为写 outbox。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public class InboxTemplate {

    private final InboxRepository repository;

    private final InboxTransaction transactions;

    private final Clock clock;

    /**
     * 创建 Inbox 模板。
     *
     * @param repository Inbox 存储，必须与业务数据使用同一数据源
     * @param transactions 在管理该数据源的事务中执行，已有事务时应加入（REQUIRED）
     * @param clock 时钟，为 {@code null} 时使用 UTC 系统时钟
     */
    public InboxTemplate(InboxRepository repository, InboxTransaction transactions, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.transactions = Objects.requireNonNull(transactions, "transactions must not be null");
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 首次处理该消息时执行业务，重复投递时直接跳过。
     *
     * @param consumerGroup 消费组；同一应用内处理逻辑不同的监听器必须使用不同的消费组
     * @param topic 主题
     * @param messageId 消息 ID
     * @param action 业务逻辑，抛出异常时登记与业务写入一起回滚
     * @return 本次执行了业务返回 {@code true}；重复消息返回 {@code false}
     */
    public boolean executeOnce(String consumerGroup, String topic, String messageId, Runnable action) {
        requireText(topic, "message topic");
        requireText(messageId, "messageId");
        Objects.requireNonNull(action, "action must not be null");
        String group = consumerGroup == null ? "" : consumerGroup.trim();
        return transactions.execute(() -> {
            if (!repository.register(group, topic.trim(), messageId.trim(), Instant.now(clock))) {
                return false;
            }
            action.run();
            return true;
        });
    }

    /**
     * 按消息信封去重执行业务，见 {@link #executeOnce(String, String, String, Runnable)}。
     */
    public boolean executeOnce(String consumerGroup, MessageEnvelope<?> message, Runnable action) {
        Objects.requireNonNull(message, "message must not be null");
        return executeOnce(consumerGroup, message.topic(), message.messageId(), action);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank for inbox consumption");
        }
    }
}
