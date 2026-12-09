package com.chaos.service.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 验证事务副作用组件在提交、回滚和无事务三种场景下的执行边界。
 */
class TransactionalSideEffectsTests {

    private final TransactionalSideEffects sideEffects = new TransactionalSideEffects();

    @Test
    void afterCommitShouldRunImmediatelyWithoutTransaction() {
        AtomicBoolean committed = new AtomicBoolean();

        sideEffects.afterCommit(() -> committed.set(true));

        assertThat(committed).isTrue();
    }

    @Test
    void onRollbackShouldBeIgnoredWithoutTransaction() {
        AtomicBoolean rolledBack = new AtomicBoolean();

        sideEffects.onRollback(() -> rolledBack.set(true));

        assertThat(rolledBack).isFalse();
    }

    @Test
    void afterCommitShouldRunOnlyAfterCommitAndSkipOnRollback() {
        AtomicBoolean committed = new AtomicBoolean();
        AtomicBoolean rolledBack = new AtomicBoolean();
        TransactionTemplate transaction = transaction();

        transaction.executeWithoutResult(status -> {
            sideEffects.afterCommit(() -> committed.set(true));
            sideEffects.onRollback(() -> rolledBack.set(true));
            assertThat(committed).isFalse();
        });

        assertThat(committed).isTrue();
        assertThat(rolledBack).isFalse();

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            sideEffects.afterCommit(() -> committed.set(true));
            sideEffects.onRollback(() -> rolledBack.set(true));
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(committed).isTrue();
        assertThat(rolledBack).isTrue();
    }

    @Test
    void sideEffectFailureShouldBeLoggedInsteadOfPropagated() {
        assertThatCode(() -> sideEffects.afterCommit(() -> {
            throw new IllegalStateException("cleanup failed");
        })).doesNotThrowAnyException();
    }

    @Test
    void propagatingActionShouldReportFailureToCaller() {
        assertThatThrownBy(() -> sideEffects.afterCommitPropagating(() -> {
            throw new IllegalStateException("sync failed");
        })).isInstanceOf(IllegalStateException.class).hasMessage("sync failed");

        assertThatThrownBy(() -> transaction().executeWithoutResult(status ->
                sideEffects.afterCommitPropagating(() -> {
                    throw new IllegalStateException("after commit failed");
                }))).isInstanceOf(IllegalStateException.class).hasMessage("after commit failed");
    }

    @Test
    void hasActiveTransactionShouldFollowSpringSynchronization() {
        assertThat(sideEffects.hasActiveTransaction()).isFalse();
        transaction().executeWithoutResult(status -> assertThat(sideEffects.hasActiveTransaction()).isTrue());
        assertThat(sideEffects.hasActiveTransaction()).isFalse();
    }

    @Test
    void actionRegisteredInForeignAfterCommitCallbackShouldStillRun() {
        AtomicBoolean ran = new AtomicBoolean();
        AtomicBoolean propagatingRan = new AtomicBoolean();

        // 模拟未开启新事务的 @TransactionalEventListener(AFTER_COMMIT)：在已提交事务的 afterCommit 中登记副作用
        transaction().executeWithoutResult(status -> TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        sideEffects.afterCommit(() -> ran.set(true));
                        sideEffects.afterCommitPropagating(() -> propagatingRan.set(true));
                    }
                }));

        assertThat(ran).isTrue();
        assertThat(propagatingRan).isTrue();
    }

    @Test
    void actionRegisteredInsideOwnAfterCommitCallbackShouldRunImmediately() {
        List<String> order = new ArrayList<>();

        transaction().executeWithoutResult(status -> sideEffects.afterCommit(() -> {
            order.add("outer");
            sideEffects.afterCommit(() -> order.add("nested"));
            sideEffects.onRollback(() -> order.add("rollback"));
            order.add("outer-end");
        }));

        assertThat(order).containsExactly("outer", "nested", "outer-end");
    }

    @Test
    void supportsPropagationWithoutActualTransactionShouldBehaveAsNoTransaction() {
        AtomicBoolean committed = new AtomicBoolean();
        AtomicBoolean rolledBack = new AtomicBoolean();
        TransactionTemplate supports = transaction();
        supports.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);

        assertThatThrownBy(() -> supports.executeWithoutResult(status -> {
            assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isTrue();
            assertThat(sideEffects.hasActiveTransaction()).isFalse();
            sideEffects.afterCommit(() -> committed.set(true));
            sideEffects.onRollback(() -> rolledBack.set(true));
            assertThat(committed).isTrue();
            throw new IllegalStateException("fail after auto-committed write");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(committed).isTrue();
        assertThat(rolledBack).isFalse();
    }

    private static TransactionTemplate transaction() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:report_side_effects_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return new TransactionTemplate(new DataSourceTransactionManager(source));
    }
}
