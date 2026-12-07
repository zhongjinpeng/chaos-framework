package com.chaos.service.cqrs;

/**
 * CQRS 读模型查询（Query）契约。
 *
 * <p>代表一次无副作用的数据读取请求（例如 {@code OrderDetailQuery}），可直接投影为只读视图（Read Model / VO），
 * 无需经过写模型聚合根加载。</p>
 *
 * @param <R> 查询返回结果类型
 * @author Michael
 * @since 1.0.0
 */
public interface Query<R> {
}
