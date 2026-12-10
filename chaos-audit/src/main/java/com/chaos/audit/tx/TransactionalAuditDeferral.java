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
 *     <li>在已提交事务的提交后阶段（其他同步回调的 {@code afterCommit}，例如提交后发布的领域事件监听器）登记时，
 *     Spring 不会再回调新登记同步器的 {@code afterCommit}：本类在 {@code afterCompletion(STATUS_COMMITTED)}
 *     兜底入队一次，事件不会静默丢失；</li>
 *     <li>本类自身提交后回调中再次发布的事件立即入队；但回调里经 {@code REQUIRES_NEW} 开启的新事务拥有独立的同步列表，
 *     其中发布的成功审计登记到新事务，新事务回滚时不留下成功记录。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TransactionalAuditDeferral {

    private static final boolean AVAILABLE = detect();

    /**
     * 正在执行本组件提交后回调的已提交事务标记。标记登记在该事务的同步列表中，借此区分“仍处于已提交事务的回调阶段”
     * 与“回调里开启的 {@code REQUIRES_NEW} 新事务”（新事务拥有独立的同步列表）。
     */
    private static final ThreadLocal<Object> AFTER_COMMIT_MARKER = new ThreadLocal<>();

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
     * 若当前线程处于活跃且尚未进入提交后回调阶段的物理事务中，则登记提交后延迟回调。
     *
     * @param event 待发布的审计事件
     * @param afterCommit 事务成功提交后执行的入队回调
     * @return 已登记延迟回调时返回 {@code true}；无活跃事务或处于本组件提交后回调中时返回 {@code false}
     */
    public static boolean deferIfInTransaction(AuditEvent event, Consumer<AuditEvent> afterCommit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || inCommittedTransactionCallback()) {
            return false;
        }
        TransactionSynchronizationManager.registerSynchronization(new DeferredAudit(event, afterCommit));
        return true;
    }

    private static boolean inCommittedTransactionCallback() {
        Object marker = AFTER_COMMIT_MARKER.get();
        return marker != null && TransactionSynchronizationManager.getSynchronizations().contains(marker);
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

    /**
     * 延迟入队的同步回调：正常在 {@code afterCommit} 入队；登记时事务已处于提交后阶段（Spring 不再回调
     * {@code afterCommit}）则在 {@code afterCompletion(STATUS_COMMITTED)} 兜底入队一次。
     */
    private static final class DeferredAudit implements TransactionSynchronization {

        private final AuditEvent event;

        private final Consumer<AuditEvent> afterCommit;

        private boolean executed;

        private DeferredAudit(AuditEvent event, Consumer<AuditEvent> afterCommit) {
            this.event = event;
            this.afterCommit = afterCommit;
        }

        @Override
        public void afterCommit() {
            executed = true;
            Object previous = AFTER_COMMIT_MARKER.get();
            TransactionSynchronization marker = new TransactionSynchronization() {
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(marker);
            }
            AFTER_COMMIT_MARKER.set(marker);
            try {
                afterCommit.accept(event);
            } finally {
                if (previous == null) {
                    AFTER_COMMIT_MARKER.remove();
                } else {
                    AFTER_COMMIT_MARKER.set(previous);
                }
            }
        }

        @Override
        public void afterCompletion(int status) {
            if (executed || status != STATUS_COMMITTED) {
                return;
            }
            executed = true;
            afterCommit.accept(event);
        }
    }
}
