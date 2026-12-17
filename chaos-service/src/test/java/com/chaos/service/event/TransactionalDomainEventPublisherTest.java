package com.chaos.service.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.domain.model.DomainEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务后领域事件发布器测试。
 */
class TransactionalDomainEventPublisherTest {

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /**
     * 有事务时延迟到提交后发布。
     */
    @Test
    void shouldPublishAfterCommitWhenTransactionActive() {
        List<Object> published = new ArrayList<>();
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(published::add);
        TransactionSynchronizationManager.initSynchronization();

        publisher.publish(new SampleEvent());

        assertThat(published).isEmpty();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(published).hasSize(1);
    }

    /**
     * 提交后监听器异常不能传回调用方，否则调用方会误以为业务失败而重试。
     */
    @Test
    void shouldIsolateListenerFailureAfterCommit() {
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(event -> {
            throw new IllegalStateException("listener failed");
        });
        TransactionSynchronizationManager.initSynchronization();
        publisher.publish(new SampleEvent());

        assertThatCode(() -> TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit)).doesNotThrowAnyException();
    }

    /**
     * 无事务时立即发布，监听器异常按原样抛出。
     */
    @Test
    void shouldPropagateListenerFailureWithoutTransaction() {
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(event -> {
            throw new IllegalStateException("listener failed");
        });

        assertThatThrownBy(() -> publisher.publish(new SampleEvent())).isInstanceOf(IllegalStateException.class);
    }

    /**
     * AFTER_COMMIT 监听器内开启 REQUIRES_NEW 新事务时，新事务里发布的事件必须等新事务提交后才发布（回滚则不发布）；
     * 新事务提交触发的嵌套 AFTER_COMMIT 结束后应恢复外层标记，外层监听器后续发布仍立即生效。
     */
    @Test
    void shouldDeferEventsPublishedInsideNewTransactionStartedByAfterCommitListener() {
        List<Object> published = new ArrayList<>();
        TransactionalDomainEventPublisher[] holder = new TransactionalDomainEventPublisher[1];
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(event -> {
            published.add(((SampleEvent) event).name);
            if (!"outer".equals(((SampleEvent) event).name)) {
                return;
            }
            // 模拟 REQUIRES_NEW：挂起外层同步，开启新同步
            List<TransactionSynchronization> suspended = TransactionSynchronizationManager.getSynchronizations();
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.initSynchronization();
            holder[0].publish(new SampleEvent("rolled-back"));
            assertThat(published).as("新事务未提交前不得发布").containsExactly("outer");
            // 新事务回滚：丢弃其同步回调
            TransactionSynchronizationManager.clearSynchronization();

            // 再开一个 REQUIRES_NEW 并提交
            TransactionSynchronizationManager.initSynchronization();
            holder[0].publish(new SampleEvent("committed"));
            assertThat(published).containsExactly("outer");
            List<TransactionSynchronization> inner = TransactionSynchronizationManager.getSynchronizations();
            inner.forEach(TransactionSynchronization::afterCommit);
            TransactionSynchronizationManager.clearSynchronization();

            // 恢复外层同步
            TransactionSynchronizationManager.initSynchronization();
            suspended.forEach(TransactionSynchronizationManager::registerSynchronization);
            holder[0].publish(new SampleEvent("after-resume"));
        });
        holder[0] = publisher;
        TransactionSynchronizationManager.initSynchronization();

        publisher.publish(new SampleEvent("outer"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        assertThat(published).containsExactly("outer", "committed", "after-resume");
    }

    /**
     * 同事务发布时即使处于活跃事务中也立即同步派发，不等待 AFTER_COMMIT。
     */
    @Test
    void shouldPublishImmediatelyInsideActiveTransactionWhenPublishInTransactionCalled() {
        List<Object> published = new ArrayList<>();
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(published::add);
        TransactionSynchronizationManager.initSynchronization();

        publisher.publishAllInTransaction(List.of(new SampleEvent("audit-1"), new SampleEvent("audit-2")));

        assertThat(published).hasSize(2);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    /**
     * 同事务发布的监听器异常必须向上传播，以便触发当前业务事务原子回滚。
     */
    @Test
    void shouldPropagateListenerFailureInsideActiveTransactionWhenPublishInTransactionCalled() {
        TransactionalDomainEventPublisher publisher = new TransactionalDomainEventPublisher(event -> {
            throw new IllegalStateException("audit write failed");
        });
        TransactionSynchronizationManager.initSynchronization();

        assertThatThrownBy(() -> publisher.publishInTransaction(new SampleEvent("audit")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("audit write failed");
    }

    private static final class SampleEvent implements DomainEvent {

        private final String name;

        SampleEvent() {
            this("sample");
        }

        SampleEvent(String name) {
            this.name = name;
        }

        @Override
        public String eventId() {
            return "event-1";
        }

        @Override
        public String aggregateId() {
            return "order-1";
        }

        @Override
        public Instant occurredAt() {
            return Instant.now();
        }
    }
}
