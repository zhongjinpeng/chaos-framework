package com.chaos.service.cqrs;

/**
 * CQRS 查询总线端口。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface QueryBus {

    /**
     * 分发查询请求至匹配的 {@link QueryHandler} 并返回只读视图。
     *
     * @param query 非空查询实例
     * @param <R> 查询结果类型
     * @param <Q> 查询具体类型
     * @return 查询结果
     */
    <R, Q extends Query<R>> R ask(Q query);
}
