package com.chaos.security.api.access;

import java.util.Map;
import java.util.Objects;

/**
 * 统一访问控制授权决策结果。
 *
 * <p>封装 RBAC 与 ABAC 策略引擎的裁决效果（允许、拒绝或弃权）、命中策略标识、裁决原因及扩展上下文属性，
 * 供 Servlet 切面、Spring Security {@code AuthorizationManager} 及 API 网关过滤器统一消费。</p>
 *
 * @param effect 决策效果（默认归一为 {@link AccessEffect#ABSTAIN}）
 * @param reason 决策原因说明
 * @param policyId 命中的策略唯一标识
 * @param attributes 决策附加属性（不可变副本）
 * @author Michael
 * @since 1.0.0
 */
public record AuthorizationDecision(
        AccessEffect effect,
        String reason,
        String policyId,
        Map<String, Object> attributes
) {

    /**
     * 规范化决策字段，确保空值安全与属性集合不可变。
     */
    public AuthorizationDecision {
        effect = effect == null ? AccessEffect.ABSTAIN : effect;
        reason = Objects.requireNonNullElse(reason, "").trim();
        policyId = Objects.requireNonNullElse(policyId, "").trim();
        attributes = AccessCollections.copyAttributes(attributes);
    }

    /**
     * 创建允许访问的授权决策。
     *
     * @param policyId 命中的策略 ID
     * @param reason 允许原因
     * @return 允许决策实例
     */
    public static AuthorizationDecision allow(String policyId, String reason) {
        return new AuthorizationDecision(AccessEffect.ALLOW, reason, policyId, Map.of());
    }

    /**
     * 创建拒绝访问的授权决策。
     *
     * @param policyId 命中的策略 ID
     * @param reason 拒绝原因
     * @return 拒绝决策实例
     */
    public static AuthorizationDecision deny(String policyId, String reason) {
        return new AuthorizationDecision(AccessEffect.DENY, reason, policyId, Map.of());
    }

    /**
     * 创建不适用（弃权）的授权决策。
     *
     * @param reason 弃权原因
     * @return 弃权决策实例
     */
    public static AuthorizationDecision abstain(String reason) {
        return new AuthorizationDecision(AccessEffect.ABSTAIN, reason, "", Map.of());
    }

    /**
     * 判断当前决策是否为允许访问。
     *
     * @return 当 {@link #effect()} 为 {@link AccessEffect#ALLOW} 时返回 {@code true}
     */
    public boolean allowed() {
        return effect == AccessEffect.ALLOW;
    }

    /**
     * 判断当前决策是否为显式拒绝访问。
     *
     * @return 当 {@link #effect()} 为 {@link AccessEffect#DENY} 时返回 {@code true}
     */
    public boolean denied() {
        return effect == AccessEffect.DENY;
    }

    /**
     * 判断当前决策是否为弃权（未命中任何适用条件）。
     *
     * @return 当 {@link #effect()} 为 {@link AccessEffect#ABSTAIN} 时返回 {@code true}
     */
    public boolean abstained() {
        return effect == AccessEffect.ABSTAIN;
    }
}
