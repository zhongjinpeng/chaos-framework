package com.chaos.service.transaction;

import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务标记工具，用于“继续返回结果但撤销已完成的写入”这类导入场景。
 *
 * <p>批量导入需要把行级错误汇总成错误文件返回给用户，同时又必须保证整批数据不落库。
 * 这类场景不能靠抛异常中断，因为调用方还要组装附件响应，因此统一在此标记回滚。</p>
 *
 * <p>同时兼容声明式 {@code @Transactional} 切面事务与编程式 {@link SpringTransactionExecutor} 模板事务。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class TransactionMarks {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TransactionMarks.class);

    private static final ThreadLocal<Binding> TEMPLATE_STATUS = new ThreadLocal<>();

    private TransactionMarks() {
    }

    /**
     * 绑定编程式事务的状态，同时在该事务的同步列表里登记一个标记：之后只有当前同步列表仍包含该标记（即仍处于这个事务，
     * 或加入它的内层事务）时才使用绑定的状态。内层 {@code REQUIRES_NEW} 声明式事务拥有独立的同步列表，
     * 此时应标记内层事务，而不是外层模板事务。
     */
    static Object bind(TransactionStatus status) {
        Binding previous = TEMPLATE_STATUS.get();
        TransactionSynchronization marker = null;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 同一同步列表只登记一个标记并复用：模板在外层长事务里被循环调用时，不会每次都追加一个同步器
            marker = TransactionSynchronizationManager.getSynchronizations().stream()
                    .filter(Marker.class::isInstance)
                    .findFirst()
                    .orElse(null);
            if (marker == null) {
                marker = new Marker();
                TransactionSynchronizationManager.registerSynchronization(marker);
            }
        }
        TEMPLATE_STATUS.set(new Binding(status, marker));
        return previous;
    }

    static void restore(Object previous) {
        if (previous instanceof Binding binding) {
            TEMPLATE_STATUS.set(binding);
        } else {
            TEMPLATE_STATUS.remove();
        }
    }

    /**
     * 把当前事务标记为只回滚，已完成的写入在提交阶段全部撤销。
     *
     * <p>没有活动事务时不做任何处理，便于在单元测试或非事务调用中复用同一段导入逻辑。</p>
     */
    public static void markRollbackOnly() {
        Binding binding = TEMPLATE_STATUS.get();
        if (binding != null && binding.isCurrent()) {
            binding.status().setRollbackOnly();
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            try {
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            } catch (NoTransactionException ex) {
                // 事务既不是声明式事务，也不是 SpringTransactionExecutor 开启的（例如直接用 TransactionTemplate 开的
                // REQUIRES_NEW）：无法拿到它的状态，不能误标外层事务，只能提示调用方改用可标记的方式
                LOG.warn("TransactionMarks.markRollbackOnly() found an active transaction that was not started by "
                        + "@Transactional or SpringTransactionExecutor; it was NOT marked rollback-only. Call "
                        + "TransactionStatus.setRollbackOnly() directly or run the work through TransactionExecutor");
            }
        }
    }

    /**
     * 同步列表中的事务范围标记，本身不做任何回调。
     */
    private static final class Marker implements TransactionSynchronization {
    }

    /**
     * 编程式事务状态与其同步列表中的标记。
     */
    private record Binding(TransactionStatus status, TransactionSynchronization marker) {

        boolean isCurrent() {
            if (marker == null) {
                return true;
            }
            return TransactionSynchronizationManager.isSynchronizationActive()
                    && TransactionSynchronizationManager.getSynchronizations().contains(marker);
        }
    }
}
