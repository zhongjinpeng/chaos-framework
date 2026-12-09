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
     * 逆向补偿操作：后续步骤失败时执行；{@link #compensateOnFailure()} 为 {@code true}（默认）时本步骤自身失败也会执行。
     *
     * <p>实现必须幂等，并且能处理“正向操作没有发生或只部分生效”的情况（例如按业务单号释放库存，不存在则直接返回）：
     * 正向调用抛异常不代表远程副作用没有发生（超时、响应丢失），崩溃恢复同样会补偿崩溃时正在执行的步骤。</p>
     *
     * @param context Saga 上下文
     */
    void compensate(C context);

    /**
     * 本步骤正向执行抛出异常时是否补偿本步骤自身。
     *
     * <p>默认 {@code true}：失败的远程调用可能已部分生效，与崩溃恢复语义保持一致。仅当正向操作失败时确定没有任何副作用
     * （例如单个本地事务，异常即整体回滚）且补偿无法容忍“正向未发生”时，才返回 {@code false}。
     * 注意崩溃恢复无法区分步骤是否失败，始终会补偿崩溃时正在执行的步骤。</p>
     *
     * @return 失败时是否补偿本步骤
     */
    default boolean compensateOnFailure() {
        return true;
    }
}
