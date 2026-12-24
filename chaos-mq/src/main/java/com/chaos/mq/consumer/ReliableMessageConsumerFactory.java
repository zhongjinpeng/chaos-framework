package com.chaos.mq.consumer;

import com.chaos.core.annotation.Beta;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.idempotent.IdempotentRepository;
import com.chaos.mq.inbox.InboxMessageConsumer;
import com.chaos.mq.inbox.InboxTemplate;
import java.time.Duration;
import java.util.Objects;

/**
 * 把业务消费逻辑装配为可靠消费者：外层还原上游 trace / 租户 / 用户上下文，内层按消息 ID 幂等去重。
 *
 * <p>Kafka、RocketMQ 监听适配器与业务代码都通过 {@link #wrap(MessageConsumer)} 获得统一的消费管道，
 * 消费组、幂等窗口等参数由配置 {@code chaos.mq.consumer.*} 决定，不在每个消费者里重复书写。</p>
 *
 * <p>顺序说明：上下文还原在外层，幂等判断时的日志与指标已带上游 traceId；幂等在内层，
 * 重复消息不会进入业务逻辑。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class ReliableMessageConsumerFactory {

    private final IdempotentRepository idempotentRepository;

    private final boolean idempotentRequired;

    private final String consumerGroup;

    private final String appName;

    private final Duration idempotentTtl;

    private final Duration processingTtl;

    private final ContextHeaderTrustPolicy trustPolicy;

    private final InboxTemplate inbox;

    /**
     * 创建可靠消费者工厂。
     *
     * @param idempotentRepository 幂等存储，不需要幂等时传 {@code null}
     * @param idempotentRequired 是否要求幂等；为 {@code true} 而幂等存储为 {@code null} 时 {@link #wrap} 失败
     * @param consumerGroup 消费组，参与幂等键；多个服务消费同一 topic 时必须不同
     * @param appName 当前应用名，写入还原后的上下文
     * @param idempotentTtl 完成标记保留时长
     * @param processingTtl 处理中标记保留时长，应大于单条消息最大处理耗时
     */
    public ReliableMessageConsumerFactory(
            IdempotentRepository idempotentRepository,
            boolean idempotentRequired,
            String consumerGroup,
            String appName,
            Duration idempotentTtl,
            Duration processingTtl) {
        this(idempotentRepository, idempotentRequired, consumerGroup, appName, idempotentTtl, processingTtl,
                ContextHeaderTrustPolicy.trustNone());
    }

    /**
     * 创建带上下文消息头信任策略的可靠消费者工厂。
     *
     * @param idempotentRepository 幂等存储，不需要幂等时传 {@code null}
     * @param idempotentRequired 是否要求幂等；为 {@code true} 而幂等存储为 {@code null} 时 {@link #wrap} 失败
     * @param consumerGroup 消费组，参与幂等键；多个服务消费同一 topic 时必须不同
     * @param appName 当前应用名，写入还原后的上下文
     * @param idempotentTtl 完成标记保留时长
     * @param processingTtl 处理中标记保留时长，应大于单条消息最大处理耗时
     * @param trustPolicy 租户 / 用户消息头信任策略，为 {@code null} 时不信任任何 topic
     */
    public ReliableMessageConsumerFactory(
            IdempotentRepository idempotentRepository,
            boolean idempotentRequired,
            String consumerGroup,
            String appName,
            Duration idempotentTtl,
            Duration processingTtl,
            ContextHeaderTrustPolicy trustPolicy) {
        this(idempotentRepository, idempotentRequired, consumerGroup, appName, idempotentTtl, processingTtl,
                trustPolicy, null);
    }

    private ReliableMessageConsumerFactory(
            IdempotentRepository idempotentRepository,
            boolean idempotentRequired,
            String consumerGroup,
            String appName,
            Duration idempotentTtl,
            Duration processingTtl,
            ContextHeaderTrustPolicy trustPolicy,
            InboxTemplate inbox) {
        this.inbox = inbox;
        this.trustPolicy = trustPolicy == null ? ContextHeaderTrustPolicy.trustNone() : trustPolicy;
        this.idempotentRepository = idempotentRepository;
        this.idempotentRequired = idempotentRequired;
        this.consumerGroup = consumerGroup == null ? "" : consumerGroup.trim();
        this.appName = appName == null ? "" : appName;
        this.idempotentTtl = idempotentTtl;
        this.processingTtl = processingTtl;
    }

    /**
     * 包装业务消费者。
     *
     * @param handler 业务消费逻辑
     * @param <T> 消息体类型
     * @return 还原上下文并幂等去重的消费者
     * @throws ChaosDiagnosticException 要求幂等但没有幂等存储
     */
    public <T> MessageConsumer<T> wrap(MessageConsumer<T> handler) {
        Objects.requireNonNull(handler, "handler must not be null");
        if (inbox != null) {
            return new ContextRestoringMessageConsumer<>(
                    new InboxMessageConsumer<>(handler, inbox, consumerGroup), appName, trustPolicy);
        }
        if (idempotentRequired && idempotentRepository == null) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "MQ 消费幂等已开启，但容器中没有 IdempotentRepository",
                    "chaos.mq.consumer.idempotent-enabled 默认为 true，幂等标记需要存储",
                    "引入 chaos-redis-starter 使用 Redis 幂等存储；确实不需要幂等时设置 chaos.mq.consumer.idempotent-enabled=false"));
        }
        MessageConsumer<T> inner = idempotentRepository == null
                ? handler
                : new IdempotentMessageConsumer<>(handler, idempotentRepository, idempotentTtl, processingTtl,
                        consumerGroup);
        return new ContextRestoringMessageConsumer<>(inner, appName, trustPolicy);
    }

    /**
     * 返回使用指定消费组生成幂等键、其余设置相同的工厂。
     *
     * @param group 消费组；为空时沿用当前消费组
     * @return 指定消费组的工厂
     */
    public ReliableMessageConsumerFactory withConsumerGroup(String group) {
        return group == null || group.isBlank() || group.trim().equals(consumerGroup)
                ? this
                : new ReliableMessageConsumerFactory(idempotentRepository, idempotentRequired, group, appName,
                        idempotentTtl, processingTtl, trustPolicy, inbox);
    }

    /**
     * 返回改用 Inbox 去重、其余设置相同的工厂：去重记录与业务数据在同一数据库事务内提交，不再使用幂等存储。
     *
     * @param inbox Inbox 模板，不能为 {@code null}
     * @return 使用 Inbox 的工厂
     * @since 4.4.0
     */
    public ReliableMessageConsumerFactory withInbox(InboxTemplate inbox) {
        return new ReliableMessageConsumerFactory(idempotentRepository, idempotentRequired, consumerGroup, appName,
                idempotentTtl, processingTtl, trustPolicy,
                Objects.requireNonNull(inbox, "inbox must not be null"));
    }

    /**
     * 是否启用了消费幂等。
     *
     * @return 配置了幂等存储或 Inbox 时返回 {@code true}
     */
    public boolean idempotentEnabled() {
        return inbox != null || idempotentRepository != null;
    }

    /**
     * 返回消费组。
     *
     * @return 消费组，未配置时为空字符串
     */
    public String consumerGroup() {
        return consumerGroup;
    }
}
