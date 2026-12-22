package com.chaos.redis.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 用真实的 Spring 事务回调顺序验证，手工调用 {@code afterCommit()} 覆盖不到嵌套登记。
 */
class TransactionalCacheSynchronizerTest {

    private final TransactionTemplate transaction = new TransactionTemplate(new NoopTransactionManager());

    private final List<String> executed = new ArrayList<>();

    @Test
    void shouldRunCommittedActionOnceAfterCommit() {
        transaction.executeWithoutResult(status -> {
            register("evict");
            assertThat(executed).isEmpty();
        });

        assertThat(executed).containsExactly("evict");
    }

    @Test
    void shouldRunActionRegisteredInsideAnotherAfterCommitCallback() {
        transaction.executeWithoutResult(status ->
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        register("nested");
                    }
                }));

        assertThat(executed).containsExactly("nested");
    }

    @Test
    void shouldOnlyRunRollbackActionWhenRolledBack() {
        transaction.executeWithoutResult(status -> {
            register("evict");
            status.setRollbackOnly();
        });

        assertThat(executed).containsExactly("rollback:evict");
    }

    private void register(String name) {
        assertThat(TransactionalCacheSynchronizer.registerIfActive(
                () -> executed.add(name), () -> executed.add("rollback:" + name))).isTrue();
    }

    private static final class NoopTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
