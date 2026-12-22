package com.chaos.ai.support;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 一次由外部 AI 客户端发起的工具调用。不包含参数与结果，避免把业务数据写入指标与审计。
 *
 * @param tool       工具名称
 * @param channel    调用渠道，例如 {@code mcp}、{@code confirmation}
 * @param outcome    结果
 * @param duration   执行耗时
 * @param tenantId   租户，没有时为 {@code null}
 * @param userId     用户，没有时为 {@code null}
 * @param traceId    链路 ID，没有时为 {@code null}
 * @param occurredAt 结束时间
 * @author Michael
 * @since 4.4.0
 */
public record ToolCallEvent(String tool, String channel, Outcome outcome, Duration duration, String tenantId,
                            String userId, String traceId, Instant occurredAt) {

    public ToolCallEvent {
        Objects.requireNonNull(tool, "tool");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(outcome, "outcome");
    }

    /**
     * 调用结果。
     */
    public enum Outcome {
        /** 执行成功。 */
        SUCCESS,
        /** 执行失败。 */
        FAILURE,
        /** 需要用户确认，尚未执行。 */
        PENDING,
        /** 用户拒绝执行。 */
        REJECTED
    }
}
