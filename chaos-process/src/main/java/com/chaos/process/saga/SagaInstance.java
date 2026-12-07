package com.chaos.process.saga;

import com.chaos.core.annotation.Beta;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 持久化的 Saga 实例快照。
 *
 * <p>只记录恢复所需的信息：发起时的请求上下文标识（租户、用户、链路 ID）、已执行的步骤、已补偿的步骤和编码后的业务上下文。
 * 步骤逻辑本身不持久化，恢复时按 {@link #sagaName()} 找到已注册的 {@link SagaDefinition}。</p>
 *
 * @param sagaId 实例 ID
 * @param sagaName Saga 名称，对应 {@link SagaDefinition#name()}
 * @param tenantId 发起时的租户 ID，无租户时为空串
 * @param userId 发起时的用户 ID，无用户时为空串
 * @param traceId 发起时的链路追踪 ID，无追踪上下文时为空串
 * @param status 状态
 * @param completedSteps 已执行（或可能已执行）的步骤名称，按正向顺序
 * @param compensatedSteps 已补偿成功的步骤名称，按补偿顺序
 * @param context 编码后的上下文
 * @param lastError 最近一次失败的异常摘要，可为 {@code null}
 * @param attempts 补偿失败次数
 * @param version 乐观锁版本号，每次更新加一
 * @param createdAt 创建时间
 * @param updatedAt 最近更新时间，恢复任务据此判断实例是否已无人处理
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record SagaInstance(
        String sagaId,
        String sagaName,
        String tenantId,
        String userId,
        String traceId,
        SagaStatus status,
        List<String> completedSteps,
        List<String> compensatedSteps,
        String context,
        String lastError,
        int attempts,
        long version,
        Instant createdAt,
        Instant updatedAt
) {

    /**
     * 异常摘要最大长度，与表字段一致。
     */
    public static final int MAX_ERROR_LENGTH = 1024;

    /**
     * 兼容不携带请求上下文标识的十一参构造签名。
     *
     * @param sagaId 实例 ID
     * @param sagaName Saga 名称
     * @param status 状态
     * @param completedSteps 已完成步骤
     * @param compensatedSteps 已补偿步骤
     * @param context 编码后的上下文
     * @param lastError 最近失败摘要
     * @param attempts 补偿失败次数
     * @param version 乐观锁版本号
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public SagaInstance(
            String sagaId,
            String sagaName,
            SagaStatus status,
            List<String> completedSteps,
            List<String> compensatedSteps,
            String context,
            String lastError,
            int attempts,
            long version,
            Instant createdAt,
            Instant updatedAt) {
        this(sagaId, sagaName, "", "", "", status, completedSteps, compensatedSteps,
                context, lastError, attempts, version, createdAt, updatedAt);
    }

    /**
     * 校验必填字段并复制集合。
     */
    public SagaInstance {
        Objects.requireNonNull(sagaId, "sagaId must not be null");
        Objects.requireNonNull(sagaName, "sagaName must not be null");
        tenantId = Objects.requireNonNullElse(tenantId, "");
        userId = Objects.requireNonNullElse(userId, "");
        traceId = Objects.requireNonNullElse(traceId, "");
        Objects.requireNonNull(status, "status must not be null");
        completedSteps = completedSteps == null ? List.of() : List.copyOf(completedSteps);
        compensatedSteps = compensatedSteps == null ? List.of() : List.copyOf(compensatedSteps);
        if (lastError != null && lastError.length() > MAX_ERROR_LENGTH) {
            lastError = lastError.substring(0, MAX_ERROR_LENGTH);
        }
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }
}
