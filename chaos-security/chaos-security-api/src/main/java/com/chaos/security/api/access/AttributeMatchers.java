package com.chaos.security.api.access;

import java.util.Collection;
import java.util.Iterator;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * {@link AttributeOperator} 各常量的匹配实现。
 *
 * <p>集中放在这里而不是散在 switch 分支里：新增操作符时只要加一个方法并在枚举常量上引用它，
 * 不需要改动 {@link AttributeCondition}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
final class AttributeMatchers {

    private AttributeMatchers() {
    }

    /**
     * 属性存在。
     */
    static boolean exists(AttributeMatchContext context) {
        return context.hasLeftValue();
    }

    /**
     * 属性不存在。
     */
    static boolean notExists(AttributeMatchContext context) {
        return !context.hasLeftValue();
    }

    /**
     * 等值匹配：属性对属性时两侧都要存在，否则命中任意一个固定值即可。
     */
    static boolean equalTo(AttributeMatchContext context) {
        if (!context.hasLeftValue()) {
            return false;
        }
        if (context.referenceComparison()) {
            return context.rightValue() != null && context.leftEquals(context.rightValue());
        }
        return context.values().stream().anyMatch(context::leftEquals);
    }

    /**
     * 不等值匹配。
     */
    static boolean notEqualTo(AttributeMatchContext context) {
        if (!context.hasLeftValue()) {
            return false;
        }
        if (context.referenceComparison()) {
            return context.rightValue() != null && !context.leftEquals(context.rightValue());
        }
        return !context.values().isEmpty() && context.values().stream().noneMatch(context::leftEquals);
    }

    /**
     * 属于固定值集合；左侧是集合时表示交集非空。
     */
    static boolean in(AttributeMatchContext context) {
        if (!context.hasLeftValue()) {
            return false;
        }
        Set<String> values = context.values();
        if (context.leftValue() instanceof Collection<?> collection) {
            return collection.stream().map(AccessCollections::normalizeString).anyMatch(values::contains);
        }
        return values.contains(context.leftText());
    }

    /**
     * 不属于固定值集合。
     */
    static boolean notIn(AttributeMatchContext context) {
        return context.hasLeftValue() && !context.values().isEmpty() && !in(context);
    }

    /**
     * 大于。
     */
    static boolean greaterThan(AttributeMatchContext context) {
        return compare(context, comparison -> comparison > 0);
    }

    /**
     * 大于等于。
     */
    static boolean greaterThanOrEqual(AttributeMatchContext context) {
        return compare(context, comparison -> comparison >= 0);
    }

    /**
     * 小于。
     */
    static boolean lessThan(AttributeMatchContext context) {
        return compare(context, comparison -> comparison < 0);
    }

    /**
     * 小于等于。
     */
    static boolean lessThanOrEqual(AttributeMatchContext context) {
        return compare(context, comparison -> comparison <= 0);
    }

    /**
     * 落在两个边界值之间（闭区间，第一个值为下界、第二个值为上界）。
     *
     * <p>两个边界都是当天时刻（{@code HH:mm[:ss]}）且下界大于上界时表示跨越午夜的区间，例如
     * {@code ["22:00", "06:00"]} 表示 22:00 到次日 06:00。其他类型下界大于上界属于配置错误，
     * {@link AccessPolicyFactory} 与 {@link AttributeCondition} 会在构造期拒绝；这里兜底按空区间处理，
     * 不会把区间悄悄翻转成相反的含义。</p>
     */
    static boolean between(AttributeMatchContext context) {
        if (!context.hasLeftValue() || context.values().size() != 2) {
            return false;
        }
        Iterator<String> bounds = context.values().iterator();
        String lower = bounds.next();
        String upper = bounds.next();
        OptionalInt toLower = AttributeValues.compare(context.leftValue(), lower);
        OptionalInt toUpper = AttributeValues.compare(context.leftValue(), upper);
        if (toLower.isEmpty() || toUpper.isEmpty()) {
            return false;
        }
        boolean afterLower = toLower.getAsInt() >= 0;
        boolean beforeUpper = toUpper.getAsInt() <= 0;
        OptionalInt order = AttributeValues.compare(lower, upper);
        if (order.isPresent() && order.getAsInt() > 0) {
            return AttributeValues.crossesMidnight(lower, upper) && (afterLower || beforeUpper);
        }
        return afterLower && beforeUpper;
    }

    /**
     * BETWEEN 边界值是否下界大于上界且不是跨午夜的时刻区间。
     *
     * @param bounds 按配置顺序排列的边界值
     * @return 边界顺序非法时返回 {@code true}
     */
    static boolean reversedBetweenBounds(Collection<String> bounds) {
        if (bounds == null || bounds.size() != 2) {
            return false;
        }
        Iterator<String> iterator = bounds.iterator();
        String lower = iterator.next();
        String upper = iterator.next();
        OptionalInt order = AttributeValues.compare(lower, upper);
        return order.isPresent() && order.getAsInt() > 0 && !AttributeValues.crossesMidnight(lower, upper);
    }

    /**
     * 完整匹配任意一条正则表达式。
     */
    static boolean regex(AttributeMatchContext context) {
        return context.hasLeftValue()
                && context.values().stream().anyMatch(regex -> AttributeValues.regexMatches(context.leftValue(), regex));
    }

    /**
     * 集合包含全部指定值，字符串包含全部指定子串。
     */
    static boolean contains(AttributeMatchContext context) {
        if (!context.hasLeftValue() || context.values().isEmpty()) {
            return false;
        }
        if (context.leftValue() instanceof Collection<?> collection) {
            return AccessCollections.copyStrings(collection).containsAll(context.values());
        }
        String actual = context.leftText();
        return context.values().stream().allMatch(actual::contains);
    }

    private static boolean compare(AttributeMatchContext context, IntPredicate predicate) {
        if (!context.hasLeftValue()) {
            return false;
        }
        return context.comparand()
                .map(comparand -> AttributeValues.compare(context.leftValue(), comparand))
                .filter(OptionalInt::isPresent)
                .map(comparison -> predicate.test(comparison.getAsInt()))
                .orElse(false);
    }
}
