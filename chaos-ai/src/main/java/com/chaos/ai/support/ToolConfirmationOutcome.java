package com.chaos.ai.support;

import java.util.Objects;

/**
 * 一次需要确认的调用现在的结果，供发起调用的智能体在用户处理后取回。
 *
 * @param confirmationId 确认编号
 * @param tenantId       发起租户，没有时为空串
 * @param userId         发起用户，只有本人的请求可以查询
 * @param status         状态
 * @param text           执行结果，未执行时为空串
 * @author Michael
 * @since 4.4.0
 */
public record ToolConfirmationOutcome(String confirmationId, String tenantId, String userId, Status status,
                                      String text) {

    public ToolConfirmationOutcome {
        Objects.requireNonNull(confirmationId, "confirmationId");
        tenantId = tenantId == null ? "" : tenantId;
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(status, "status");
        text = text == null ? "" : text;
    }

    /**
     * 状态。
     */
    public enum Status {
        /** 等待用户确认。 */
        PENDING,
        /** 用户已确认，正在执行；长时间停留在这个状态说明执行过程中服务中断，结果未知。 */
        RUNNING,
        /** 已执行成功。 */
        SUCCEEDED,
        /** 已执行但失败。 */
        FAILED,
        /** 用户拒绝。 */
        REJECTED,
        /** 不存在、已过期或不属于当前用户。 */
        EXPIRED
    }
}
