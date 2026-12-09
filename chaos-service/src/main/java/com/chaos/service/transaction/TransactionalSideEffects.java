package com.chaos.service.transaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 统一登记事务提交后或回滚后的副作用。
 *
 * <p>提交后的动作在独立于业务事务的时机执行，默认异常只记录日志，不影响已经提交的业务；
 * 回滚动作只在当前事务确实回滚时执行，用于清理本次已经写入的外部对象（例如先存储后入库的临时文件）。</p>
 *
 * <p><b>事务判定：</b>只有存在真实的物理事务（{@link TransactionSynchronizationManager#isActualTransactionActive()}）
 * 时才延迟到提交后执行；{@code PROPAGATION_SUPPORTS} 等仅开启同步、没有真实事务的作用域按无事务处理：
 * 提交后动作立即执行，回滚动作忽略（此时的写库已自动提交，不存在可回滚的事务）。</p>
 *
 * <p><b>提交后阶段登记：</b>在已提交事务的 AFTER_COMMIT 回调中（例如未开启新事务的
 * {@code @TransactionalEventListener(AFTER_COMMIT)}）再登记的动作，Spring 不会再触发其 {@code afterCommit}。
 * 本组件自身回调中登记的动作借助回调标记立即执行；其它回调中登记的动作在该事务的
 * {@code afterCompletion(STATUS_COMMITTED)} 阶段补偿执行，保证不会静默丢失。补偿执行时 Spring 会吞掉异常，
 * 因此 {@link #afterCommitPropagating(Runnable)} 在该场景下只能记录错误日志。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class TransactionalSideEffects {

    private static final Logger log = LoggerFactory.getLogger(TransactionalSideEffects.class);

    private static final String AFTER_COMMIT_PHASE = "事务提交后";

    /**
     * 正在执行本组件 AFTER_COMMIT 回调的已提交事务标记。标记登记在该事务的同步列表中，借此区分
     * “仍处于已提交事务的回调阶段”与“回调里开启的 {@code REQUIRES_NEW} 新事务”（新事务拥有独立的同步列表）。
     */
    private static final ThreadLocal<TransactionSynchronization> AFTER_COMMIT_MARKER = new ThreadLocal<>();

    /**
     * 在当前事务提交后执行动作；当前没有事务时立即执行。
     *
     * <p>动作异常只记录错误日志，不向调用方传播，也不改变已经提交的事务结果。</p>
     *
     * @param action 提交后需要执行的副作用；不得为 {@code null}
     */
    public void afterCommit(Runnable action) {
        if (!canDeferToCommit()) {
            runQuietly(AFTER_COMMIT_PHASE, action);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new AfterCommitAction(() -> runQuietly(AFTER_COMMIT_PHASE, action)));
    }

    /**
     * 在当前事务提交后执行动作并让异常向调用方传播；当前没有事务时立即执行。
     *
     * <p>用于跨服务通知等必须让调用方感知失败的业务动作；普通清理动作应使用 {@link #afterCommit(Runnable)}。</p>
     *
     * @param action 提交后需要执行且失败必须上报的副作用；不得为 {@code null}
     */
    public void afterCommitPropagating(Runnable action) {
        if (!canDeferToCommit()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new AfterCommitAction(action));
    }

    /**
     * 判断当前线程是否处于真实的活动事务中。
     *
     * <p>仅开启事务同步而没有物理事务（如 {@code PROPAGATION_SUPPORTS}）时返回 {@code false}。</p>
     *
     * @return 当前存在活动事务时返回 {@code true}
     */
    public boolean hasActiveTransaction() {
        return TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive();
    }

    /**
     * 在当前事务回滚后执行清理动作；当前没有事务时忽略。
     *
     * <p>动作异常只记录错误日志，避免覆盖原始业务异常。</p>
     *
     * @param action 回滚后需要执行的清理动作；不得为 {@code null}
     */
    public void onRollback(Runnable action) {
        if (!hasActiveTransaction() || inCommittedTransactionCallback()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                            runQuietly("事务回滚后", action);
                        }
                    }
                });
    }

    private boolean canDeferToCommit() {
        return hasActiveTransaction() && !inCommittedTransactionCallback();
    }

    /**
     * 当前同步列表是否属于正在执行本组件 AFTER_COMMIT 回调的已提交事务：此时再登记同步回调不会触发，必须立即执行。
     */
    private static boolean inCommittedTransactionCallback() {
        TransactionSynchronization marker = AFTER_COMMIT_MARKER.get();
        return marker != null && TransactionSynchronizationManager.getSynchronizations().contains(marker);
    }

    private static void runQuietly(String phase, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            log.error("{}副作用执行失败，请人工核对", phase, ex);
        }
    }

    /**
     * 提交后动作的同步回调：正常在 {@code afterCommit} 执行；若登记时事务已处于 AFTER_COMMIT 阶段
     * （Spring 不再回调 {@code afterCommit}），则在 {@code afterCompletion(STATUS_COMMITTED)} 补偿执行一次。
     */
    private static final class AfterCommitAction implements TransactionSynchronization {

        private final Runnable action;

        private boolean executed;

        private AfterCommitAction(Runnable action) {
            this.action = action;
        }

        @Override
        public void afterCommit() {
            executed = true;
            runInCommittedCallback(action);
        }

        @Override
        public void afterCompletion(int status) {
            if (executed || status != STATUS_COMMITTED) {
                return;
            }
            executed = true;
            runQuietly(AFTER_COMMIT_PHASE, action);
        }

        private static void runInCommittedCallback(Runnable action) {
            TransactionSynchronization previous = AFTER_COMMIT_MARKER.get();
            TransactionSynchronization marker = new TransactionSynchronization() {
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(marker);
            }
            AFTER_COMMIT_MARKER.set(marker);
            try {
                action.run();
            } finally {
                if (previous == null) {
                    AFTER_COMMIT_MARKER.remove();
                } else {
                    AFTER_COMMIT_MARKER.set(previous);
                }
            }
        }
    }
}
