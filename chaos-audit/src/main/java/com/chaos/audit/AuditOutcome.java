package com.chaos.audit;

/**
 * 审计事件结果。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum AuditOutcome {

    /**
     * 操作成功。
     */
    SUCCESS,

    /**
     * 操作失败。
     */
    FAILURE,

    /**
     * 操作被拒绝。
     */
    DENIED
}
