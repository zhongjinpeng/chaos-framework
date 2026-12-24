package com.chaos.process.actuate;

import com.chaos.core.context.RequestContext;
import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.jspecify.annotations.Nullable;

/**
 * 流程引擎与 Saga 运维 Actuator 端点（默认关闭，通过 {@code chaos.process.ops-endpoint.enabled=true} 开启）。
 *
 * <p>支持查询 {@code COMPENSATION_FAILED} 等状态的 Saga 实例、手工触发重试补偿或人工标记已解决、
 * 以及清理过期终态 Saga 与已完结流程记录。</p>
 *
 * <p>补偿重试、标记已解决和清理是破坏性操作且不区分租户：每次调用都会打一条 WARN 日志（含操作人与结果），
 * 清理的保留期不得小于最小保留期（默认 {@link #DEFAULT_MINIMUM_RETENTION}），避免一次调用抹掉全部补偿证据和流程历史。
 * 开启该端点时应把它放在独立的管理端口并单独授权。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosProcessOps")
public class ProcessOpsEndpoint {

    private static final int DEFAULT_LIMIT = 50;

    private static final int MAX_LIMIT = 500;

    /**
     * 清理终态记录时默认的最小保留期。
     *
     * @since 4.4.0
     */
    public static final Duration DEFAULT_MINIMUM_RETENTION = Duration.ofDays(1);

    private static final Logger log = LoggerFactory.getLogger(ProcessOpsEndpoint.class);

    private final SagaCoordinator sagaCoordinator;

    private final ProcessEngine processEngine;

    private final Clock clock;

    private volatile OpsAuditRecorder auditRecorder = OpsAuditRecorder.noop();

    private final Duration minimumRetention;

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
        this(sagaCoordinator, processEngine, clock, DEFAULT_MINIMUM_RETENTION);
    }

    /**
     * 创建指定最小保留期的流程与 Saga 运维端点。
     *
     * @param sagaCoordinator Saga 协调器
     * @param processEngine 流程引擎，可为 {@code null}
     * @param clock 时钟
     * @param minimumRetention 清理允许的最小保留期；为 {@code null} 或负数时使用 {@link #DEFAULT_MINIMUM_RETENTION}
     * @since 4.4.0
     */
    public ProcessOpsEndpoint(
            SagaCoordinator sagaCoordinator,
            @Nullable ProcessEngine processEngine,
            @Nullable Clock clock,
            @Nullable Duration minimumRetention) {
        this.sagaCoordinator = Objects.requireNonNull(sagaCoordinator, "sagaCoordinator must not be null");
        this.processEngine = processEngine;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.minimumRetention = minimumRetention == null || minimumRetention.isNegative()
                ? DEFAULT_MINIMUM_RETENTION
                : minimumRetention;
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
            log.warn("Ops endpoint chaosProcessOps marked saga resolved: sagaId={}, succeeded={}, reason={}, "
                    + "operator={}", sagaId.trim(), ok, reason, operator());
            audit("saga-resolve", true, "sagaId", sagaId.trim(), "succeeded", ok, "reason", reason);
            return result;
        }
        if ("retry".equals(effectiveAction)) {
            boolean ok = sagaCoordinator.retryCompensation(sagaId.trim());
            result.put("succeeded", ok);
            log.warn("Ops endpoint chaosProcessOps retried saga compensation: sagaId={}, succeeded={}, operator={}",
                    sagaId.trim(), ok, operator());
            audit("saga-retry", true, "sagaId", sagaId.trim(), "succeeded", ok);
            return result;
        }
        throw new IllegalArgumentException("Unsupported action: " + action + " (expected retry or resolve)");
    }

    /**
     * 清理早于保留期的终态 Saga 记录及已完结流程历史。
     *
     * @param olderThan 保留期，为空或为负时默认 30 天；不得小于最小保留期
     * @param limit 单批最大清理条数，默认 500
     * @return 清理统计
     * @throws InvalidEndpointRequestException 保留期小于最小保留期（HTTP 400）
     */
    @DeleteOperation
    public Map<String, Object> purgeTerminalRecords(
            @Nullable Duration olderThan,
            @Nullable Integer limit) {
        Duration retention = olderThan == null || olderThan.isNegative() ? Duration.ofDays(30) : olderThan;
        if (retention.compareTo(minimumRetention) < 0) {
            log.warn("Ops endpoint chaosProcessOps rejected terminal record purge: olderThan={} is below the minimum "
                    + "retention {}, operator={}", retention, minimumRetention, operator());
            audit("purge", false, "olderThan", retention, "minimumRetention", minimumRetention);
            throw new InvalidEndpointRequestException(
                    "olderThan must not be less than the minimum retention " + minimumRetention,
                    "olderThan " + retention + " is below the minimum retention " + minimumRetention);
        }
        int effectiveLimit = normalizeLimit(limit, MAX_LIMIT);
        Instant cutoff = Instant.now(clock).minus(retention);
        int deletedSagas = sagaCoordinator.deleteTerminalBefore(cutoff, effectiveLimit);
        int deletedProcesses = processEngine == null ? 0 : processEngine.purgeCompletedBefore(cutoff, effectiveLimit);
        log.warn("Ops endpoint chaosProcessOps purged terminal records: before={}, limit={}, deletedSagas={}, "
                + "deletedProcesses={}, operator={}", cutoff, effectiveLimit, deletedSagas, deletedProcesses, operator());
        audit("purge", true, "before", cutoff, "limit", effectiveLimit,
                "deletedSagas", deletedSagas, "deletedProcesses", deletedProcesses);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("before", cutoff.toString());
        result.put("deletedSagas", deletedSagas);
        result.put("deletedProcesses", deletedProcesses);
        return result;
    }

    private static String operator() {
        String userId = RequestContext.userId();
        return userId == null || userId.isBlank() ? "unknown" : userId;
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

    /**
     * 设置运维操作审计出口；未设置时只保留 WARN 日志。
     *
     * @param auditRecorder 审计出口，为 {@code null} 时恢复为空实现
     * @return 当前端点
     * @since 4.4.0
     */
    public ProcessOpsEndpoint setOpsAuditRecorder(OpsAuditRecorder auditRecorder) {
        this.auditRecorder = auditRecorder == null ? OpsAuditRecorder.noop() : auditRecorder;
        return this;
    }

    private void audit(String action, boolean accepted, Object... keyValues) {
        OpsAuditRecorder.recordQuietly(auditRecorder,
                OpsAuditEvent.ofCurrentRequest("chaosProcessOps", action, accepted, OpsAuditEvent.details(keyValues)));
    }
}
