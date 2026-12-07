package com.chaos.service.transaction;

import java.util.function.Supplier;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 基于 Spring {@link TransactionTemplate} 的编程式事务执行器实现。
 *
 * <p>执行期间将当前 {@link TransactionStatus} 绑定到 {@link TransactionMarks}，
 * 确保业务代码在编程式事务内调用 {@link TransactionMarks#markRollbackOnly()} 同样安全生效。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SpringTransactionExecutor implements TransactionExecutor {

    private final TransactionTemplate transactionTemplate;

    /**
     * 创建 Spring 事务执行器。
     *
     * @param transactionTemplate Spring 事务模板
     */
    public SpringTransactionExecutor(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 在 Spring 事务中执行有返回值的逻辑。
     */
    @Override
    public <T> T execute(Supplier<T> action) {
        return transactionTemplate.execute(status -> {
            TransactionStatus previous = TransactionMarks.bind(status);
            try {
                return action.get();
            } finally {
                TransactionMarks.restore(previous);
            }
        });
    }

    /**
     * 在 Spring 事务中执行无返回值的逻辑。
     */
    @Override
    public void execute(Runnable action) {
        transactionTemplate.executeWithoutResult(status -> {
            TransactionStatus previous = TransactionMarks.bind(status);
            try {
                action.run();
            } finally {
                TransactionMarks.restore(previous);
            }
        });
    }
}
