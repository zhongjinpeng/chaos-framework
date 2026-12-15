package com.chaos.security.api.access;

/**
 * 通用授权策略。
 *
 * @author Michael
 * @since 1.0.0
 */
public interface AuthorizationPolicy {

    /**
     * 策略 ID。
     */
    String id();

    /**
     * 执行授权决策。
     */
    AuthorizationDecision decide(AuthorizationRequest request);
}
