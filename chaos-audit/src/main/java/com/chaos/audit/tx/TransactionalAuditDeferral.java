package com.chaos.audit.tx;

import com.chaos.audit.AuditEvent;
import java.util.function.Consumer;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 审计事件事务提交后延迟投递适配器。
 *
 * <p>设计目的：异步审计发布器在独立工作线程上落库，不共享业务线程数据库事务。若在未提交事务内直接将
 * {@code SUCCESS} 审计事件入队，业务随后回滚时会留下“操作成功但实际已回滚”的失真审计记录。
 * 本组件基于 Spring {@link TransactionSynchronizationManager} 将成功审计延迟到事务 {@code afterCommit} 阶段再入队。</p>
 *
 * <p>重要约束：</p>
 * <ul>
 *     <li>{@code spring-tx} 为可选依赖，调用前须先检查 {@link #isAvailable()}；</li>
 *     <li>当调用本身已处于 {@code afterCommit} 回调栈内时（此时 {@code isSynchronizationActive()} 仍为 {@code true}，
 *     但 Spring 已完成同步器快照遍历），不可再次注册新同步器，否则事件会被静默丢弃；本类通过线程局部重入标记自动识别并交由调用方立即入队。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TransactionalAuditDeferral {

    private static final boolean AVAILABLE = detect();

    private static final ThreadLocal<Boolean> IN_AFTER_COMMIT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private TransactionalAuditDeferral() {
    }

    /**
     * 判断当前类路径是否包含 {@code spring-tx} 事务同步管理器。
     *
     * @return {@code spring-tx} 可用时返回 {@code true}
     */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /**
     * 若当前线程处于活跃且尚未进入提交后回调阶段的物理事务中，则注册 {@code afterCommit} 延迟回调。
     *
     * @param event 待发布的审计事件
     * @param afterCommit 事务成功提交后执行的入队回调
     * @return 已注册延迟回调时返回 {@code true}；无活跃事务或已处于 {@code afterCommit} 阶段时返回 {@code false}
     */
    public static boolean deferIfInTransaction(AuditEvent event, Consumer<AuditEvent> afterCommit) {
        if (Boolean.TRUE.equals(IN_AFTER_COMMIT.get())) {
            return false;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                IN_AFTER_COMMIT.set(Boolean.TRUE);
                try {
                    afterCommit.accept(event);
                } finally {
                    IN_AFTER_COMMIT.remove();
                }
            }
        });
        return true;
    }

    private static boolean detect() {
        try {
            Class.forName("org.springframework.transaction.support.TransactionSynchronizationManager",
                    false, TransactionalAuditDeferral.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }
}
