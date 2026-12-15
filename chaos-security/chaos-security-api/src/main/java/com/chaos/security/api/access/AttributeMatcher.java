package com.chaos.security.api.access;

/**
 * 单个操作符的匹配实现，由 {@link AttributeOperator} 常量持有。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
interface AttributeMatcher {

    /**
     * 判断条件是否匹配。
     */
    boolean matches(AttributeMatchContext context);
}
