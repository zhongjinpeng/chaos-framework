package com.chaos.service.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.RuleBasedTransactionAttribute;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 编程式事务内嵌套 {@code REQUIRES_NEW} 声明式事务时，{@link TransactionMarks#markRollbackOnly()} 应标记内层事务。
 *
 * @author Michael
 * @since 1.0.0
 */
class TransactionMarksNestedTest {

    @Test
    void shouldMarkInnerRequiresNewTransactionInsteadOfOuterTemplateTransaction() {
        RecordingTransactionManager txManager = new RecordingTransactionManager();
        SpringTransactionExecutor executor = new SpringTransactionExecutor(new TransactionTemplate(txManager));
        Runnable importBatch = requiresNewProxy(txManager, TransactionMarks::markRollbackOnly);

        executor.execute(importBatch);

        // 内层（2 号）事务回滚，外层模板（1 号）事务正常提交
        assertThat(txManager.outcomes).containsExactly("rollback:2", "commit:1");
    }

    @Test
    void shouldMarkTemplateTransactionWhenInnerDeclarativeTransactionJoinsIt() {
        RecordingTransactionManager txManager = new RecordingTransactionManager();
        SpringTransactionExecutor executor = new SpringTransactionExecutor(new TransactionTemplate(txManager));

        executor.execute(TransactionMarks::markRollbackOnly);

        assertThat(txManager.outcomes).containsExactly("rollback:1");
    }

    private static Runnable requiresNewProxy(RecordingTransactionManager txManager, Runnable target) {
        RuleBasedTransactionAttribute attribute = new RuleBasedTransactionAttribute();
        attribute.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        MatchAlwaysTransactionAttributeSource source = new MatchAlwaysTransactionAttributeSource();
        source.setTransactionAttribute(attribute);
        ProxyFactory factory = new ProxyFactory(target);
        factory.addInterface(Runnable.class);
        factory.addAdvice(new TransactionInterceptor((TransactionManager) txManager, source));
        return (Runnable) factory.getProxy();
    }

    /**
     * 支持挂起的桩事务管理器：按开启顺序编号，记录每个物理事务的提交或回滚。
     */
    private static final class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        private final List<String> outcomes = new CopyOnWriteArrayList<>();

        private final AtomicInteger sequence = new AtomicInteger();

        private Tx current;

        @Override
        protected Object doGetTransaction() {
            return new Tx(current);
        }

        @Override
        protected boolean isExistingTransaction(Object transaction) {
            return ((Tx) transaction).existing != null;
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            Tx tx = (Tx) transaction;
            tx.id = sequence.incrementAndGet();
            current = tx;
        }

        @Override
        protected Object doSuspend(Object transaction) {
            Tx suspended = current;
            current = null;
            return suspended;
        }

        @Override
        protected void doResume(Object transaction, Object suspendedResources) {
            current = (Tx) suspendedResources;
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            outcomes.add("commit:" + ((Tx) status.getTransaction()).id);
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            outcomes.add("rollback:" + ((Tx) status.getTransaction()).id);
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            ((Tx) status.getTransaction()).existing.rollbackOnly = true;
        }

        @Override
        protected void doCleanupAfterCompletion(Object transaction) {
            current = null;
        }

        private static final class Tx {

            private final Tx existing;

            private int id;

            private boolean rollbackOnly;

            private Tx(Tx existing) {
                this.existing = existing;
            }
        }
    }
}
