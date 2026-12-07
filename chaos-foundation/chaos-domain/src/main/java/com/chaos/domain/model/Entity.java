package com.chaos.domain.model;

import java.util.Objects;

/**
 * DDD 领域实体抽象基类。
 *
 * <p>实体以唯一标识（Identity）而非属性值定义相等性：只要运行时类型一致且 {@link #id()} 非空相等，
 * 即视为同一业务实体。值对象请实现 {@link ValueObject} 并使用 Java {@code record}。</p>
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

    @Override
    public int hashCode() {
        ID currentId = id();
        return currentId == null ? System.identityHashCode(this) : Objects.hash(getClass(), currentId);
    }
}
