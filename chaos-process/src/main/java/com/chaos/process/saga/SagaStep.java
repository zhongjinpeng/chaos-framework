package com.chaos.process.saga;

/**
 * 分布式 Saga 编排单步契约（正向动作 + 逆向幂等补偿）。
 *
 * @param <C> Saga 共享执行上下文类型
 * @author Michael
 * @since 1.0.0
 */
public interface SagaStep<C> {

    /**
     * 步骤唯一逻辑名称（用于追踪、指标与补偿日志）。
     *
     * @return 步骤名称
     */
    String name();

    /**
     * 执行当前步骤的正向业务操作。
     *
     * @param context Saga 上下文
     */
    void execute(C context);

    /**
     * 当后续步骤失败时执行的逆向补偿操作（实现必须保证幂等性）。
     *
     * @param context Saga 上下文
     */
    void compensate(C context);
}
