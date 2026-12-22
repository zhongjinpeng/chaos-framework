package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 一次实际发往厂商的模型调用。回退时每次尝试各产生一个事件。
 *
 * <p>事件不包含提示词与回复内容，可以直接用于指标与审计；需要记录内容时请在业务层自行处理并做好脱敏。</p>
 *
 * @param model        逻辑模型名称
 * @param provider     厂商连接名称
 * @param modelId      模型 ID；成功时为厂商实际返回的 ID
 * @param stream       是否流式调用
 * @param outcome      结果
 * @param errorCode    失败时的错误码，其它情况为 {@code null}
 * @param finishReason 成功时的停止原因，其它情况为 {@code null}
 * @param usage        成功时的 token 用量，其它情况为 {@link TokenUsage#EMPTY}
 * @param duration     耗时（流式调用为从发起到结束）
 * @param tenantId     发起调用时的租户，没有时为 {@code null}
 * @param userId       发起调用时的用户，没有时为 {@code null}
 * @param traceId      发起调用时的链路 ID，没有时为 {@code null}
 * @param occurredAt   调用结束时间
 * @param cost         估算费用；没有配置单价或厂商未返回用量时为 {@code null}
 * @param promptRef    所用提示词模板的 {@code 名称@版本}，没有时为 {@code null}
 * @author Michael
 * @since 4.1.0
 */
public record AiCallEvent(String model, String provider, String modelId, boolean stream, Outcome outcome,
                          AiErrorCode errorCode, FinishReason finishReason, TokenUsage usage, Duration duration,
                          String tenantId, String userId, String traceId, Instant occurredAt,
                          AiCost cost, String promptRef) {

    public AiCallEvent {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(outcome, "outcome");
        usage = usage == null ? TokenUsage.EMPTY : usage;
        duration = duration == null ? Duration.ZERO : duration;
        occurredAt = occurredAt == null ? Instant.now() : occurredAt;
    }

    /**
     * 创建不含费用与提示词信息的事件。
     */
    public AiCallEvent(String model, String provider, String modelId, boolean stream, Outcome outcome,
                       AiErrorCode errorCode, FinishReason finishReason, TokenUsage usage, Duration duration,
                       String tenantId, String userId, String traceId, Instant occurredAt) {
        this(model, provider, modelId, stream, outcome, errorCode, finishReason, usage, duration, tenantId, userId,
                traceId, occurredAt, null, null);
    }

    /**
     * 调用结果。
     */
    public enum Outcome {
        /** 成功。 */
        SUCCESS,
        /** 失败，见 {@link AiCallEvent#errorCode()}。 */
        FAILURE,
        /** 调用方取消了流式调用。 */
        CANCELLED
    }
}
