package com.chaos.domain.specification;

import java.util.Objects;

/**
 * DDD 规约模式（Specification Pattern）函数式契约。
 *
 * <p>将散落在 Service 中的复杂业务校验规则或准入条件显式建模为可复用、可布尔组合（{@code and}/{@code or}/{@code not}）
 * 的一等领域对象，支持脱离数据库进行纯内存单元测试。</p>
 *
 * @param <T> 待判定的领域对象类型
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface Specification<T> {

    /**
     * 判断候选领域对象是否满足当前业务规约。
     *
     * @param candidate 候选对象
     * @return 满足规约返回 {@code true}
     */
    boolean isSatisfiedBy(T candidate);

    /**
     * 与另一条规约进行逻辑与（AND）组合。
     *
     * @param other 另一条规约
     * @return 组合后的新规约
     */
    default Specification<T> and(Specification<? super T> other) {
        Objects.requireNonNull(other, "other specification must not be null");
        return candidate -> this.isSatisfiedBy(candidate) && other.isSatisfiedBy(candidate);
    }

    /**
     * 与另一条规约进行逻辑或（OR）组合。
     *
     * @param other 另一条规约
     * @return 组合后的新规约
     */
    default Specification<T> or(Specification<? super T> other) {
        Objects.requireNonNull(other, "other specification must not be null");
        return candidate -> this.isSatisfiedBy(candidate) || other.isSatisfiedBy(candidate);
    }

    /**
     * 对当前规约取反（NOT）。
     *
     * @return 取反后的新规约
     */
    default Specification<T> not() {
        return candidate -> !this.isSatisfiedBy(candidate);
    }
}
