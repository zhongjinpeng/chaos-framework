package com.chaos.security.api.access;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * ABAC 属性匹配条件。
 *
 * <p>描述单条属性断言（属性与固定值比较，或左属性与右属性动态比较），并支持在 {@code DENY} 策略下识别因属性缺失
 * 导致的“否定条件不可判定”状态（XACML MustBePresent 语义），避免资源属性漏传时跨租户拒绝策略静默失效。</p>
 *
 * @param left 左侧属性引用
 * @param operator 比较操作符
 * @param right 右侧属性引用（属性间比较时非空）
 * @param values 固定比较值集合
 * @author Michael
 * @since 1.0.0
 */
public record AttributeCondition(
        AttributeReference left,
        AttributeOperator operator,
        AttributeReference right,
        Set<String> values
) {

    /**
     * 规范化属性条件。
     */
    public AttributeCondition {
        operator = operator == null ? AttributeOperator.EQ : operator;
        values = AccessCollections.copyStrings(values);
        if (operator == AttributeOperator.BETWEEN && AttributeMatchers.reversedBetweenBounds(values)) {
            throw new IllegalArgumentException("BETWEEN 下界不能大于上界：" + values
                    + "（只有当天时刻 HH:mm[:ss] 允许下界大于上界，表示跨越午夜）");
        }
    }

    /**
     * 左右属性相等。
     */
    public static AttributeCondition eq(AttributeReference left, AttributeReference right) {
        return new AttributeCondition(left, AttributeOperator.EQ, right, Set.of());
    }

    /**
     * 属性等于固定值。
     */
    public static AttributeCondition eq(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.EQ, null, singleValue(value));
    }

    /**
     * 左右属性不相等。
     */
    public static AttributeCondition notEq(AttributeReference left, AttributeReference right) {
        return new AttributeCondition(left, AttributeOperator.NOT_EQ, right, Set.of());
    }

    /**
     * 属性不等于固定值。
     */
    public static AttributeCondition notEq(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.NOT_EQ, null, singleValue(value));
    }

    /**
     * 属性属于固定值集合。
     */
    public static AttributeCondition in(AttributeReference left, Set<String> values) {
        return new AttributeCondition(left, AttributeOperator.IN, null, values);
    }

    /**
     * 属性不属于固定值集合。
     */
    public static AttributeCondition notIn(AttributeReference left, Set<String> values) {
        return new AttributeCondition(left, AttributeOperator.NOT_IN, null, values);
    }

    /**
     * 属性必须存在。
     */
    public static AttributeCondition exists(AttributeReference left) {
        return new AttributeCondition(left, AttributeOperator.EXISTS, null, Set.of());
    }

    /**
     * 属性必须不存在。
     */
    public static AttributeCondition notExists(AttributeReference left) {
        return new AttributeCondition(left, AttributeOperator.NOT_EXISTS, null, Set.of());
    }

    /**
     * 属性大于固定值。
     */
    public static AttributeCondition gt(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.GT, null, singleValue(value));
    }

    /**
     * 属性大于等于固定值。
     */
    public static AttributeCondition gte(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.GTE, null, singleValue(value));
    }

    /**
     * 属性小于固定值。
     */
    public static AttributeCondition lt(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.LT, null, singleValue(value));
    }

    /**
     * 属性小于等于固定值。
     */
    public static AttributeCondition lte(AttributeReference left, String value) {
        return new AttributeCondition(left, AttributeOperator.LTE, null, singleValue(value));
    }

    /**
     * 属性落在闭区间 [from, to] 内。
     *
     * <p>{@code from}、{@code to} 都是当天时刻且 {@code from} 晚于 {@code to} 时表示跨越午夜的区间，
     * 例如 {@code between(environment.time, "22:00", "06:00")}；其他类型 {@code from} 大于 {@code to} 时抛出
     * {@link IllegalArgumentException}。</p>
     */
    public static AttributeCondition between(AttributeReference left, String from, String to) {
        Set<String> bounds = new LinkedHashSet<>();
        bounds.add(AccessCollections.normalizeString(from));
        bounds.add(AccessCollections.normalizeString(to));
        return new AttributeCondition(left, AttributeOperator.BETWEEN, null, bounds);
    }

    /**
     * 属性完整匹配正则表达式。
     */
    public static AttributeCondition regex(AttributeReference left, String regex) {
        return new AttributeCondition(left, AttributeOperator.REGEX, null, singleValue(regex));
    }

    /**
     * 属性包含全部指定值。
     */
    public static AttributeCondition contains(AttributeReference left, Set<String> values) {
        return new AttributeCondition(left, AttributeOperator.CONTAINS, null, values);
    }

    /**
     * 判断条件是否匹配，具体规则由 {@link AttributeOperator} 常量自带的匹配实现决定。
     */
    public boolean matches(AuthorizationRequest request) {
        return operator.matches(new AttributeMatchContext(
                resolve(left, request),
                resolve(right, request),
                right != null,
                values));
    }

    /**
     * 否定型条件（{@code NOT_EQ}、{@code NOT_IN}）是否因为属性缺失而无法判定。
     *
     * <p>否定型条件在属性缺失时返回"不匹配"，这对 ALLOW 策略是安全的，但会让
     * "{@code resource.tenantId NOT_EQ subject.tenantId} 时拒绝"这类 DENY 策略在属性漏传时静默失效。
     * {@link AbacAuthorizationPolicy} 对 DENY 策略把无法判定视为命中（XACML MustBePresent 语义），
     * 即无法证明"相等/属于"时按拒绝处理。</p>
     *
     * @param request 授权请求
     * @return 否定型条件的左侧属性缺失，或属性对属性比较时右侧属性缺失，返回 {@code true}
     * @since 1.0.0
     */
    public boolean isIndeterminateNegation(AuthorizationRequest request) {
        if (operator != AttributeOperator.NOT_EQ && operator != AttributeOperator.NOT_IN) {
            return false;
        }
        if (resolve(left, request) == null) {
            return true;
        }
        return right != null && resolve(right, request) == null;
    }

    private static Object resolve(AttributeReference reference, AuthorizationRequest request) {
        return reference == null ? null : reference.resolve(request).orElse(null);
    }

    private static Set<String> singleValue(String value) {
        String normalized = AccessCollections.normalizeString(value);
        if (normalized.isBlank()) {
            return Set.of();
        }
        Set<String> values = new LinkedHashSet<>();
        values.add(normalized);
        return values;
    }
}
