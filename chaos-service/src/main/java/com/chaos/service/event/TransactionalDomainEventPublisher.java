package com.chaos.service.event;

import com.chaos.domain.model.DomainEvent;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务提交后发布领域事件的实现。
 *
 * <p>如果当前存在活跃事务，进程内事件在 AFTER_COMMIT 阶段发布，保证监听器看到的数据已持久化；
 * 若容器配置了 {@link OutboxIntegrationEventRelay} 且本次调用并非由 {@code relay(aggregate)} 发起，
 * 则同步在<strong>当前事务内</strong>触发匹配的 {@link IntegrationEventConverter} 写入 Outbox。
 * 如果没有活跃事务，立即发布。</p>
 *
 * <p><b>监听器约束（重要）：</b>AFTER_COMMIT 阶段原事务已经提交，但事务资源仍绑定在当前线程上。
 * 按 Spring {@link TransactionSynchronization#afterCommit()} 的约定，监听器如果以默认的
 * {@code REQUIRED} 传播写库，会加入一个已经提交的事务，写入<b>不会被再次提交而静默丢失</b>。
 * 需要写库的监听器必须声明 {@code @Transactional(propagation = Propagation.REQUIRES_NEW)}；
 * 需要可靠投递的场景应使用 outbox（chaos-mq）在业务事务内落库。</p>
 *
 * <p><b>异常隔离：</b>AFTER_COMMIT 阶段事务已经提交，监听器抛出的异常如果传回调用方，
 * 调用方会误以为业务失败而重试，造成重复数据。因此提交后发布的监听器异常只记录日志、不向上抛出，
 * 并继续执行后续同步回调。无事务时立即发布，异常按原样抛出。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TransactionalDomainEventPublisher implements DomainEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TransactionalDomainEventPublisher.class);

    private static final ThreadLocal<Boolean> IN_AFTER_COMMIT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final ApplicationEventPublisher applicationEventPublisher;

    private final Supplier<OutboxIntegrationEventRelay> outboxRelaySupplier;

    /**
     * 创建基于事务同步机制的领域事件发布器。
     *
     * @param applicationEventPublisher Spring 事件发布器，不能为空
     */
    public TransactionalDomainEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this(applicationEventPublisher, () -> null);
    }

    /**
     * 创建支持自动触发集成事件 Outbox 桥接的领域事件发布器。
     *
     * @param applicationEventPublisher Spring 事件发布器，不能为空
     * @param outboxRelaySupplier Outbox 集成事件中继器延迟提供器
     */
    public TransactionalDomainEventPublisher(
            ApplicationEventPublisher applicationEventPublisher,
            Supplier<OutboxIntegrationEventRelay> outboxRelaySupplier) {
        this.applicationEventPublisher = Objects.requireNonNull(
                applicationEventPublisher, "applicationEventPublisher must not be null");
        this.outboxRelaySupplier = outboxRelaySupplier == null ? () -> null : outboxRelaySupplier;
    }

    @Override
    public void publish(DomainEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        OutboxIntegrationEventRelay relay = outboxRelaySupplier.get();
        if (relay != null && !relay.isRelaying(event)) {
            relay.enqueueConverted(event);
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && !Boolean.TRUE.equals(IN_AFTER_COMMIT.get())) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishAfterCommit(event);
                }
            });
        } else {
            applicationEventPublisher.publishEvent(event);
        }
    }

    private void publishAfterCommit(DomainEvent event) {
        IN_AFTER_COMMIT.set(Boolean.TRUE);
        try {
            applicationEventPublisher.publishEvent(event);
        } catch (RuntimeException ex) {
            log.error("Domain event listener failed after transaction commit, eventType={}; "
                    + "the business transaction is already committed", event.getClass().getName(), ex);
        } finally {
            IN_AFTER_COMMIT.remove();
        }
    }
}
