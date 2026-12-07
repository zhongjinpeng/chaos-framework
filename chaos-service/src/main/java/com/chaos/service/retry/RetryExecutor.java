package com.chaos.service.retry;

import java.util.function.Supplier;

/**
 * 应用层同步重试执行器契约。
 *
 * <p>封装瞬态故障（如乐观锁冲突、短暂网络抖动）的可控重试策略，避免业务代码手写循环与退避等待逻辑。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public interface RetryExecutor {

    /**
     * 按默认可重试异常策略执行有返回值操作。
     *
     * @param action 待执行操作
     * @param <T> 返回值类型
     * @return 执行结果
     */
    <T> T execute(Supplier<T> action);

    /**
     * 按默认可重试异常策略执行无返回值操作。
     *
     * @param action 待执行操作
     */
    void execute(Runnable action);

    /**
     * 仅在抛出指定异常类型（或其子类）时触发重试并执行有返回值操作。
     *
     * @param action 待执行操作
     * @param retryOn 触发重试的异常类型列表
     * @param <T> 返回值类型
     * @return 执行结果
     */
    @SuppressWarnings("unchecked")
    <T> T execute(Supplier<T> action, Class<? extends Throwable>... retryOn);

    /**
     * 仅在抛出指定异常类型（或其子类）时触发重试并执行无返回值操作。
     *
     * @param action 待执行操作
     * @param retryOn 触发重试的异常类型列表
     */
    @SuppressWarnings("unchecked")
    void execute(Runnable action, Class<? extends Throwable>... retryOn);
}
