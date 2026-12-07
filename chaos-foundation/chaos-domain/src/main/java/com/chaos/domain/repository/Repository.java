package com.chaos.domain.repository;

import com.chaos.domain.model.AggregateRoot;
import java.util.Optional;

/**
 * DDD 聚合仓储输出端口（Hexagonal Outbound Port）。
 *
 * <p>仓储仅面向 {@link AggregateRoot} 提供集合语义的持久化抽象，屏蔽底层 MyBatis/JPA/Redis 表结构细节；
 * 领域层定义具体子接口，基础设施层提供适配器实现并负责领域模型与持久化模型（PO）的双向映射。</p>
 *
 * @param <A> 聚合根类型
 * @param <ID> 聚合根标识类型
 * @author Michael
 * @since 1.0.0
 */
public interface Repository<A extends AggregateRoot<ID>, ID> {

    /**
     * 按唯一标识加载聚合根。
     *
     * @param id 聚合根标识
     * @return 命中的聚合根；不存在时返回 {@link Optional#empty()}
     */
    Optional<A> findById(ID id);

    /**
     * 保存聚合根（新增或状态变更持久化）。
     *
     * @param aggregate 待持久化的聚合根实例
     */
    void save(A aggregate);

    /**
     * 移除指定聚合根（逻辑删除或物理删除由基础设施适配器决定）。
     *
     * @param aggregate 待移除的聚合根实例
     */
    default void remove(A aggregate) {
        throw new UnsupportedOperationException("remove is not implemented by " + getClass().getName());
    }
}
