package com.chaos.service.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link TransactionMarks} 与 {@link SpringTransactionExecutor} 协作回滚单元测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class TransactionMarksTest {

    @Test
    void shouldMarkRollbackOnlyInsideSpringTransactionExecutorWithoutThrowingNoTransactionException() {
        AtomicBoolean committed = new AtomicBoolean(false);
        AtomicBoolean rolledBack = new AtomicBoolean(false);
        PlatformTransactionManager txManager = new StubTransactionManager(committed, rolledBack);
        SpringTransactionExecutor executor = new SpringTransactionExecutor(new TransactionTemplate(txManager));

        String result = executor.execute(() -> {
            TransactionMarks.markRollbackOnly();
            return "error-report-generated";
        });

        assertThat(result).isEqualTo("error-report-generated");
        assertThat(committed.get()).isFalse();
        assertThat(rolledBack.get()).isTrue();
    }

    @Test
    void shouldNoopWhenCalledOutsideTransaction() {
        assertThatCode(TransactionMarks::markRollbackOnly).doesNotThrowAnyException();
    }

    private static final class StubTransactionManager extends AbstractPlatformTransactionManager {

        private final AtomicBoolean committed;
        private final AtomicBoolean rolledBack;

        private StubTransactionManager(AtomicBoolean committed, AtomicBoolean rolledBack) {
            this.committed = committed;
            this.rolledBack = rolledBack;
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            committed.set(true);
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rolledBack.set(true);
        }

        @Override
        protected void doSetRollbackOnly(DefaultTransactionStatus status) {
            status.setRollbackOnly();
        }
    }
}
