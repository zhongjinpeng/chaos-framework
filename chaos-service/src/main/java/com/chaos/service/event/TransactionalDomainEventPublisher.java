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
 * <p><b>嵌套事务：</b>AFTER_COMMIT 监听器中直接发布的事件立即发布（原事务已提交，再登记回调不会触发）；
 * 监听器内通过 {@code REQUIRES_NEW} 开启的新事务里发布的事件登记到新事务，提交后才发布、回滚则丢弃。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TransactionalDomainEventPublisher implements DomainEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TransactionalDomainEventPublisher.class);

    /**
     * 正在执行 AFTER_COMMIT 回调的已提交事务标记。标记本身登记在该事务的同步列表中，借此区分
     * “仍处于已提交事务的回调阶段”与“回调里开启的 {@code REQUIRES_NEW} 新事务”（新事务拥有独立的同步列表）。
     */
    private static final ThreadLocal<TransactionSynchronization> AFTER_COMMIT_MARKER = new ThreadLocal<>();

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
        if (TransactionSynchronizationManager.isSynchronizationActive() && !inCommittedTransactionCallback()) {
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

    @Override
    public void publishInTransaction(DomainEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        OutboxIntegrationEventRelay relay = outboxRelaySupplier.get();
        if (relay != null && !relay.isRelaying(event)) {
            relay.enqueueConverted(event);
        }
        applicationEventPublisher.publishEvent(event);
    }

    /**
     * 当前同步列表是否属于正在执行 AFTER_COMMIT 回调的已提交事务：此时再登记同步回调永远不会触发，必须立即发布。
     */
    private static boolean inCommittedTransactionCallback() {
        TransactionSynchronization marker = AFTER_COMMIT_MARKER.get();
        return marker != null && TransactionSynchronizationManager.getSynchronizations().contains(marker);
    }

    private void publishAfterCommit(DomainEvent event) {
        TransactionSynchronization previous = AFTER_COMMIT_MARKER.get();
        TransactionSynchronization marker = new TransactionSynchronization() {
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(marker);
        }
        AFTER_COMMIT_MARKER.set(marker);
        try {
            applicationEventPublisher.publishEvent(event);
        } catch (RuntimeException ex) {
            log.error("Domain event listener failed after transaction commit, eventType={}; "
                    + "the business transaction is already committed", event.getClass().getName(), ex);
        } finally {
            if (previous == null) {
                AFTER_COMMIT_MARKER.remove();
            } else {
                AFTER_COMMIT_MARKER.set(previous);
            }
        }
    }
}
