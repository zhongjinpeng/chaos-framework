package com.chaos.redis.cache;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 两级缓存与 Spring 声明式/编程式事务同步适配器。
 *
 * <p>当当前线程处于活跃的 Spring 事务同步上下文时，将 L2 共享缓存写入/删除及跨实例 L1 失效广播延迟到
 * {@code afterCommit} 阶段执行，并在事务回滚（{@code afterCompletion != STATUS_COMMITTED}）时执行本地脏数据清理回调，
 * 避免事务未提交前删除 L2 引发并发旧值回填或事务回滚后残留未提交脏缓存。</p>
 *
 * <p>在其他组件的 {@code afterCommit} 回调中登记时，Spring 不会再触发新回调的 {@code afterCommit}，
 * 此时改在 {@code afterCompletion(STATUS_COMMITTED)} 中补执行，避免缓存淘汰静默丢失。</p>
 *
 * <p>{@code spring-tx} 为可选依赖；当类路径不存在事务模块时自动降级为立即执行，保持无事务场景零行为变化。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class TransactionalCacheSynchronizer {

    private static final boolean AVAILABLE = detectSpringTx();

    private static final ThreadLocal<Boolean> IN_SYNCHRONIZATION_CALLBACK = new ThreadLocal<>();

    private TransactionalCacheSynchronizer() {
    }

    /**
     * 判断当前线程是否处于活跃的 Spring 事务同步上下文且尚未进入回调栈。
     *
     * @return 处于活跃事务同步中返回 {@code true}
     */
    static boolean isActive() {
        if (!AVAILABLE || Boolean.TRUE.equals(IN_SYNCHRONIZATION_CALLBACK.get())) {
            return false;
        }
        return SpringTxRegistrar.isActive();
    }

    /**
     * 若当前线程存在活跃的 Spring 事务同步且尚未进入提交/完成回调栈，则注册事务同步钩子。
     *
     * @param afterCommit 事务提交成功后执行的动作（可为 {@code null}）
     * @param onRollback 事务未提交（回滚或状态未知）完成时执行的清理动作（可为 {@code null}）
     * @return 已成功挂载到当前事务同步器时返回 {@code true}；无事务或不可用时返回 {@code false}
     */
    static boolean registerIfActive(Runnable afterCommit, Runnable onRollback) {
        if (!AVAILABLE || Boolean.TRUE.equals(IN_SYNCHRONIZATION_CALLBACK.get())) {
            return false;
        }
        return SpringTxRegistrar.register(afterCommit, onRollback);
    }

    private static boolean detectSpringTx() {
        try {
            Class.forName(
                    "org.springframework.transaction.support.TransactionSynchronizationManager",
                    false,
                    TransactionalCacheSynchronizer.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    private static final class SpringTxRegistrar {

        private SpringTxRegistrar() {
        }

        private static boolean isActive() {
            return TransactionSynchronizationManager.isSynchronizationActive();
        }

        private static boolean register(Runnable afterCommit, Runnable onRollback) {
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                return false;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                private boolean committedActionInvoked;

                @Override
                public void afterCommit() {
                    committedActionInvoked = true;
                    runInCallback(afterCommit);
                }

                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        runInCallback(onRollback);
                    } else if (!committedActionInvoked) {
                        afterCommit();
                    }
                }
            });
            return true;
        }

        private static void runInCallback(Runnable action) {
            if (action == null) {
                return;
            }
            IN_SYNCHRONIZATION_CALLBACK.set(Boolean.TRUE);
            try {
                action.run();
            } finally {
                IN_SYNCHRONIZATION_CALLBACK.remove();
            }
        }
    }
}
