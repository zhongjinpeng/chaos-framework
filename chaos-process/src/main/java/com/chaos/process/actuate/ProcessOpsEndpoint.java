package com.chaos.process.actuate;

import com.chaos.process.ProcessEngine;
import com.chaos.process.saga.SagaCoordinator;
import com.chaos.process.saga.SagaInstance;
import com.chaos.process.saga.SagaStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.lang.Nullable;

/**
 * 流程引擎与 Saga 运维 Actuator 端点（默认关闭，通过 {@code chaos.process.ops-endpoint.enabled=true} 开启）。
 *
 * <p>支持查询 {@code COMPENSATION_FAILED} 等状态的 Saga 实例、手工触发重试补偿或人工标记已解决、
 * 以及清理过期终态 Saga 与已完结流程记录。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosProcessOps")
public class ProcessOpsEndpoint {

    private static final int DEFAULT_LIMIT = 50;

    private static final int MAX_LIMIT = 500;

    private final SagaCoordinator sagaCoordinator;

    private final ProcessEngine processEngine;

    private final Clock clock;

    /**
     * 创建流程与 Saga 运维端点。
     *
     * @param sagaCoordinator Saga 协调器
     * @param processEngine 流程引擎，可为 {@code null}
     * @param clock 时钟
     */
    public ProcessOpsEndpoint(
            SagaCoordinator sagaCoordinator,
            @Nullable ProcessEngine processEngine,
            @Nullable Clock clock) {
        this.sagaCoordinator = Objects.requireNonNull(sagaCoordinator, "sagaCoordinator must not be null");
        this.processEngine = processEngine;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 按状态分页查询 Saga 实例（默认查询 {@code COMPENSATION_FAILED}）。
     *
     * @param status 状态名，为空时默认 {@code COMPENSATION_FAILED}
     * @param offset 起始偏移量，默认 0
     * @param limit 单页上限，默认 50
     * @return Saga 实例摘要列表
     */
    @ReadOperation
    public Map<String, Object> inspectSagas(
            @Nullable String status,
            @Nullable Integer offset,
            @Nullable Integer limit) {
        SagaStatus targetStatus = status == null || status.isBlank()
                ? SagaStatus.COMPENSATION_FAILED
                : SagaStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        int effectiveOffset = offset == null ? 0 : Math.max(offset, 0);
        int effectiveLimit = normalizeLimit(limit, DEFAULT_LIMIT);
        List<Map<String, Object>> items = sagaCoordinator
                .findByStatus(targetStatus, effectiveOffset, effectiveLimit)
                .stream()
                .map(ProcessOpsEndpoint::toSummary)
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", targetStatus.name());
        result.put("offset", effectiveOffset);
        result.put("limit", effectiveLimit);
        result.put("items", items);
        return result;
    }

    /**
     * 对指定异常 Saga 执行补偿重试（{@code retry}）或人工标记已解决（{@code resolve}）。
     *
     * @param sagaId Saga 实例 ID
     * @param action 操作类型：{@code retry}（默认）或 {@code resolve}
     * @param reason {@code resolve} 时的解决原因说明
     * @return 操作结果
     */
    @WriteOperation
    public Map<String, Object> handleSaga(
            String sagaId,
            @Nullable String action,
            @Nullable String reason) {
        if (sagaId == null || sagaId.isBlank()) {
            throw new IllegalArgumentException("sagaId must not be blank");
        }
        String effectiveAction = action == null || action.isBlank()
                ? "retry"
                : action.trim().toLowerCase(Locale.ROOT);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sagaId", sagaId.trim());
        result.put("action", effectiveAction);
        if ("resolve".equals(effectiveAction)) {
            boolean ok = sagaCoordinator.markResolved(sagaId.trim(), reason);
            result.put("succeeded", ok);
            return result;
        }
        if ("retry".equals(effectiveAction)) {
            boolean ok = sagaCoordinator.retryCompensation(sagaId.trim());
            result.put("succeeded", ok);
            return result;
        }
        throw new IllegalArgumentException("Unsupported action: " + action + " (expected retry or resolve)");
    }

    /**
     * 清理早于保留期的终态 Saga 记录及已完结流程历史。
     *
     * @param olderThan 保留期，默认 30 天
     * @param limit 单批最大清理条数，默认 500
     * @return 清理统计
     */
    @DeleteOperation
    public Map<String, Object> purgeTerminalRecords(
            @Nullable Duration olderThan,
            @Nullable Integer limit) {
        Duration retention = olderThan == null || olderThan.isNegative() ? Duration.ofDays(30) : olderThan;
        int effectiveLimit = normalizeLimit(limit, MAX_LIMIT);
        Instant cutoff = Instant.now(clock).minus(retention);
        int deletedSagas = sagaCoordinator.deleteTerminalBefore(cutoff, effectiveLimit);
        int deletedProcesses = processEngine == null ? 0 : processEngine.purgeCompletedBefore(cutoff, effectiveLimit);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("before", cutoff.toString());
        result.put("deletedSagas", deletedSagas);
        result.put("deletedProcesses", deletedProcesses);
        return result;
    }

    private static int normalizeLimit(Integer limit, int defaultValue) {
        if (limit == null || limit <= 0) {
            return defaultValue;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static Map<String, Object> toSummary(SagaInstance instance) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sagaId", instance.sagaId());
        summary.put("sagaName", instance.sagaName());
        summary.put("tenantId", instance.tenantId());
        summary.put("userId", instance.userId());
        summary.put("traceId", instance.traceId());
        summary.put("status", instance.status().name());
        summary.put("completedSteps", instance.completedSteps());
        summary.put("compensatedSteps", instance.compensatedSteps());
        summary.put("lastError", instance.lastError());
        summary.put("attempts", instance.attempts());
        summary.put("version", instance.version());
        summary.put("createdAt", instance.createdAt());
        summary.put("updatedAt", instance.updatedAt());
        return summary;
    }
}
