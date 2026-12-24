package com.chaos.mybatis.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.diagnostic.ChaosDiagnosticException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务内租户物理路由守卫测试：事务已经在一个库上取得连接后，中途切到另一个物理路由的租户必须被拒绝。
 */
class TransactionRouteGuardTest {

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void withoutTransactionEveryStatementMayUseItsOwnRoute() {
        TransactionRouteGuard.requireSameRoute("tenant-a-db");
        TransactionRouteGuard.requireSameRoute("tenant-b-db");

        assertThat(TransactionRouteGuard.bindIfAbsent("x")).isEqualTo("x");
    }

    @Test
    void switchingRouteInsideATransactionIsRejected() {
        beginTransaction();

        TransactionRouteGuard.requireSameRoute("tenant-a-db");
        TransactionRouteGuard.requireSameRoute("tenant-a-db");

        assertThatThrownBy(() -> TransactionRouteGuard.requireSameRoute("tenant-b-db"))
                .isInstanceOf(ChaosDiagnosticException.class)
                .hasMessageContaining("Tenant route changed inside a transaction");
        assertThatThrownBy(() -> TransactionRouteGuard.requireSameRoute(""))
                .isInstanceOf(ChaosDiagnosticException.class);
    }

    @Test
    void routeBindingIsReleasedWhenTheTransactionCompletes() {
        beginTransaction();
        TransactionRouteGuard.requireSameRoute("tenant-a-db");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        TransactionSynchronizationManager.clearSynchronization();

        beginTransaction();
        TransactionRouteGuard.requireSameRoute("tenant-b-db");
    }

    /**
     * 外层事务挂起（REQUIRES_NEW）期间，内层事务可以使用另一个路由；恢复后外层仍绑定原路由。
     */
    @Test
    void suspendedTransactionKeepsItsOwnRoute() {
        beginTransaction();
        TransactionRouteGuard.requireSameRoute("tenant-a-db");
        var outer = TransactionSynchronizationManager.getSynchronizations();
        outer.forEach(TransactionSynchronization::suspend);
        TransactionSynchronizationManager.clearSynchronization();

        beginTransaction();
        TransactionRouteGuard.requireSameRoute("tenant-b-db");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        TransactionSynchronizationManager.clearSynchronization();

        TransactionSynchronizationManager.initSynchronization();
        outer.forEach(TransactionSynchronizationManager::registerSynchronization);
        outer.forEach(TransactionSynchronization::resume);
        assertThatThrownBy(() -> TransactionRouteGuard.requireSameRoute("tenant-b-db"))
                .isInstanceOf(ChaosDiagnosticException.class);
        TransactionRouteGuard.requireSameRoute("tenant-a-db");
    }

    private static void beginTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }
}
