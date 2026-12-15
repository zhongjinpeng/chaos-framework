package com.chaos.domain.model;

import java.util.Objects;

/**
 * DDD 领域实体抽象基类。
 *
 * <p>实体以唯一标识（Identity）而非属性值定义相等性：只要运行时类型一致且 {@link #id()} 非空相等，
 * 即视为同一业务实体。值对象请实现 {@link ValueObject} 并使用 Java {@code record}。</p>
 *
 * <p>{@link #hashCode()} 只取决于运行时类型，在标识分配前后保持不变：新建实体先放入 {@code HashSet}/{@code HashMap}
 * 再由仓储回填 ID 时，集合仍能找到它。代价是同类实体在哈希表中落在同一个桶里，大集合应以 ID 为键而不是以实体本身为键。</p>
 *
 * @param <ID> 实体标识类型
 * @author Michael
 * @since 1.0.0
 */
public abstract class Entity<ID> {

    /**
     * 返回实体唯一标识。
     *
     * @return 唯一标识（尚未分配时可为 {@code null}）
     */
    public abstract ID id();

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (other == null || getClass() != other.getClass()) {
            return false;
        }
        Entity<?> that = (Entity<?>) other;
        ID currentId = id();
        return currentId != null && Objects.equals(currentId, that.id());
    }

    /**
     * 返回只依赖运行时类型的稳定哈希值。
     *
     * <p>不能使用 ID 计算：ID 通常在持久化时才分配，哈希值随之改变会让已放入哈希集合的实体"丢失"。
     * 相等的实体运行时类型必然相同，因此与 {@link #equals(Object)} 一致。</p>
     */
    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
