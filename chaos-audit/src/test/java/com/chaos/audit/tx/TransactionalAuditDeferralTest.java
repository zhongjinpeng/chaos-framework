package com.chaos.audit.tx;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link TransactionalAuditDeferral} 在提交、回滚、提交后阶段与嵌套新事务下的投递时机。
 *
 * @author Michael
 * @since 1.0.0
 */
class TransactionalAuditDeferralTest {

    private final StubTransactionManager txManager = new StubTransactionManager();

    private final TransactionTemplate transaction = new TransactionTemplate(txManager);

    private final List<String> delivered = new CopyOnWriteArrayList<>();

    @Test
    void shouldNotDeferWithoutTransaction() {
        assertThat(TransactionalAuditDeferral.deferIfInTransaction(event("a"), this::deliver)).isFalse();
        assertThat(delivered).isEmpty();
    }

    @Test
    void shouldDeliverOnlyAfterCommit() {
        transaction.executeWithoutResult(status -> {
            assertThat(TransactionalAuditDeferral.deferIfInTransaction(event("a"), this::deliver)).isTrue();
            assertThat(delivered).isEmpty();
        });

        assertThat(delivered).containsExactly("a");
    }

    @Test
    void shouldDiscardOnRollback() {
        transaction.executeWithoutResult(status -> {
            TransactionalAuditDeferral.deferIfInTransaction(event("a"), this::deliver);
            status.setRollbackOnly();
        });

        assertThat(delivered).isEmpty();
    }

    /**
     * 其他同步回调的 afterCommit（例如提交后发布的领域事件监听器）中登记：Spring 不再回调 afterCommit，
     * 由 afterCompletion 兜底投递一次。
     */
    @Test
    void shouldDeliverWhenRegisteredDuringAnotherAfterCommitCallback() {
        transaction.executeWithoutResult(status -> TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        assertThat(TransactionalAuditDeferral.deferIfInTransaction(event("late"),
                                TransactionalAuditDeferralTest.this::deliver)).isTrue();
                    }
                }));

        assertThat(delivered).containsExactly("late");
    }

    @Test
    void shouldDeliverImmediatelyWhenPublishedFromOwnAfterCommitCallback() {
        transaction.executeWithoutResult(status -> TransactionalAuditDeferral.deferIfInTransaction(event("outer"),
                outer -> {
                    deliver(outer);
                    assertThat(TransactionalAuditDeferral.deferIfInTransaction(event("nested"), this::deliver))
                            .isFalse();
                }));

        assertThat(delivered).containsExactly("outer");
    }

    @Test
    void shouldDeferToRequiresNewTransactionOpenedInAfterCommitCallback() {
        TransactionTemplate requiresNew = new TransactionTemplate(txManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        transaction.executeWithoutResult(status -> TransactionalAuditDeferral.deferIfInTransaction(event("outer"),
                outer -> {
                    deliver(outer);
                    requiresNew.executeWithoutResult(inner -> {
                        assertThat(TransactionalAuditDeferral.deferIfInTransaction(event("rolled-back"),
                                this::deliver)).isTrue();
                        inner.setRollbackOnly();
                    });
                    requiresNew.executeWithoutResult(inner ->
                            TransactionalAuditDeferral.deferIfInTransaction(event("committed"), this::deliver));
                }));

        assertThat(delivered).containsExactly("outer", "committed");
    }

    private void deliver(AuditEvent event) {
        delivered.add(event.action());
    }

    private static AuditEvent event(String action) {
        return AuditEvent.builder(action, AuditOutcome.SUCCESS).build();
    }

    /**
     * 支持挂起的桩事务管理器（REQUIRES_NEW 需要挂起外层事务）。
     */
    private static final class StubTransactionManager extends AbstractPlatformTransactionManager {

        private Object current;

        @Override
        protected Object doGetTransaction() {
            return new Object[] {current};
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((Object[]) transaction)[0] != null;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            current = transaction;
        }

        @Override
        protected Object doSuspend(Object transaction) {
            Object suspended = current;
            current = null;
            return suspended;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            current = suspendedResources;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            current = null;
        }
    }
}
