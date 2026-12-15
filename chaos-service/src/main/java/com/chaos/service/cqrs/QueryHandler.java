package com.chaos.service.cqrs;

/**
 * CQRS 查询处理器契约（每种 {@link Query} 严格对应唯一处理器）。
 *
 * @param <Q> 查询类型
 * @param <R> 查询结果类型
 * @author Michael
 * @since 1.0.0
 */
public interface QueryHandler<Q extends Query<R>, R> {

    /**
     * 返回当前处理器负责处理的查询类型。
     *
     * @return 查询 {@link Class}
     */
    Class<Q> queryType();

    /**
     * 执行只读查询并返回投影视图。
     *
     * @param query 查询参数对象
     * @return 查询结果
     */
    R handle(Q query);
}
