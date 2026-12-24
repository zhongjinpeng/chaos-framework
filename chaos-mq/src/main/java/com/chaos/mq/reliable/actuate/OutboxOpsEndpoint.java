package com.chaos.mq.reliable.actuate;

import com.chaos.core.context.RequestContext;
import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.ReliableMessage;
import com.chaos.mq.reliable.ReliableMessageStatus;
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
 * Outbox 可靠消息运维端点（默认关闭，通过 {@code chaos.mq.outbox.ops-endpoint.enabled=true} 显式开启）。
 *
 * <p>提供死信/积压分页查询、单条与批量死信重放、以及历史死信归档清理，
 * 用于在故障恢复后解除 {@code /actuator/health} 死信阈值告警闭环。</p>
 *
 * <p>重放和清理是破坏性操作且不区分租户：每次调用都会打一条 WARN 日志（含操作人与结果），清理的保留期不得小于
 * 最小保留期（默认 {@link #DEFAULT_MINIMUM_RETENTION}），避免一次调用抹掉全部死信证据。
 * 开启该端点时应把它放在独立的管理端口并单独授权。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosMqOutboxOps")
public class OutboxOpsEndpoint {

    private static final int DEFAULT_LIMIT = 50;

    private static final int MAX_LIMIT = 500;

    /**
     * 清理死信时默认的最小保留期。
     *
     * @since 4.4.0
     */
    public static final Duration DEFAULT_MINIMUM_RETENTION = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(OutboxOpsEndpoint.class);

    private final OutboxMessageRepository repository;

    private final Clock clock;

    private final Duration minimumRetention;

    /**
     * 创建 Outbox 运维端点。
     *
     * @param repository Outbox 仓储
     */
    public OutboxOpsEndpoint(OutboxMessageRepository repository) {
        this(repository, Clock.systemUTC());
    }

    /**
     * 创建指定时钟的 Outbox 运维端点。
     *
     * @param repository Outbox 仓储
     * @param clock 时钟
     */
    public OutboxOpsEndpoint(OutboxMessageRepository repository, Clock clock) {
        this(repository, clock, DEFAULT_MINIMUM_RETENTION);
    }

    /**
     * 创建指定时钟和最小保留期的 Outbox 运维端点。
     *
     * @param repository Outbox 仓储
     * @param clock 时钟
     * @param minimumRetention 清理死信允许的最小保留期；为 {@code null} 或负数时使用 {@link #DEFAULT_MINIMUM_RETENTION}
     * @since 4.4.0
     */
    public OutboxOpsEndpoint(OutboxMessageRepository repository, Clock clock, Duration minimumRetention) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.minimumRetention = minimumRetention == null || minimumRetention.isNegative()
                ? DEFAULT_MINIMUM_RETENTION
                : minimumRetention;
    }

    /**
     * 查询各状态统计摘要与指定状态（默认 {@code DEAD_LETTER}）的消息列表。
     *
     * @param status 状态名，为空时默认 {@code DEAD_LETTER}
     * @param offset 起始偏移量，默认 0
     * @param limit 单页条数，默认 50，上限 500
     * @return 统计摘要与消息元数据列表
     */
    @ReadOperation
    public Map<String, Object> inspect(
            @Nullable String status,
            @Nullable Integer offset,
            @Nullable Integer limit) {
        ReliableMessageStatus targetStatus = parseStatus(status);
        int effectiveOffset = offset == null ? 0 : Math.max(offset, 0);
        int effectiveLimit = normalizeLimit(limit, DEFAULT_LIMIT);
        List<Map<String, Object>> items = repository.findByStatus(targetStatus, effectiveOffset, effectiveLimit)
                .stream()
                .map(OutboxOpsEndpoint::toSummary)
                .toList();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (ReliableMessageStatus candidate : ReliableMessageStatus.values()) {
            counts.put(candidate.name(), repository.countByStatus(candidate));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", targetStatus.name());
        result.put("offset", effectiveOffset);
        result.put("limit", effectiveLimit);
        result.put("counts", counts);
        result.put("items", items);
        return result;
    }

    private volatile OpsAuditRecorder auditRecorder = OpsAuditRecorder.noop();

    /**
     * 重放单条或批量死信消息（重置为 {@code PENDING} 且 {@code retryTimes=0}）。
     *
     * @param messageId 指定消息 ID；为空时按 {@code limit} 批量重放
     * @param limit 批量重放最大条数，默认 100
     * @return 重放结果
     */
    @WriteOperation
    public Map<String, Object> replayDeadLetters(
            @Nullable String messageId,
            @Nullable Integer limit) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (messageId != null && !messageId.isBlank()) {
            boolean replayed = repository.replayDeadLetter(messageId.trim());
            result.put("mode", "single");
            result.put("messageId", messageId.trim());
            result.put("replayed", replayed ? 1 : 0);
            log.warn("Ops endpoint chaosMqOutboxOps replayed a dead letter: messageId={}, replayed={}, operator={}",
                    messageId.trim(), replayed, operator());
            audit("replay", true, "messageId", messageId.trim(), "replayed", replayed ? 1 : 0);
            return result;
        }
        int effectiveLimit = normalizeLimit(limit, 100);
        int replayed = repository.replayDeadLetters(effectiveLimit);
        log.warn("Ops endpoint chaosMqOutboxOps replayed dead letters in batch: limit={}, replayed={}, operator={}",
                effectiveLimit, replayed, operator());
        audit("replay", true, "limit", effectiveLimit, "replayed", replayed);
        result.put("mode", "batch");
        result.put("limit", effectiveLimit);
        result.put("replayed", replayed);
        return result;
    }

    /**
     * 清理早于指定保留期的死信记录。
     *
     * @param olderThan 保留时长（例如 {@code P7D}），为空或为负时默认 7 天；不得小于最小保留期
     * @param limit 单批最大删除条数，默认 500
     * @return 删除结果
     * @throws InvalidEndpointRequestException 保留时长小于最小保留期（HTTP 400）
     */
    @DeleteOperation
    public Map<String, Object> purgeDeadLetters(
            @Nullable Duration olderThan,
            @Nullable Integer limit) {
        Duration retention = olderThan == null || olderThan.isNegative() ? Duration.ofDays(7) : olderThan;
        if (retention.compareTo(minimumRetention) < 0) {
            log.warn("Ops endpoint chaosMqOutboxOps rejected dead letter purge: olderThan={} is below the minimum "
                    + "retention {}, operator={}", retention, minimumRetention, operator());
            audit("purge", false, "olderThan", retention, "minimumRetention", minimumRetention);
            throw new InvalidEndpointRequestException(
                    "olderThan must not be less than the minimum retention " + minimumRetention,
                    "olderThan " + retention + " is below the minimum retention " + minimumRetention);
        }
        int effectiveLimit = normalizeLimit(limit, MAX_LIMIT);
        Instant cutoff = Instant.now(clock).minus(retention);
        int deleted = repository.deleteDeadLettersBefore(cutoff, effectiveLimit);
        log.warn("Ops endpoint chaosMqOutboxOps purged dead letters: updatedBefore={}, limit={}, deleted={}, "
                + "operator={}", cutoff, effectiveLimit, deleted, operator());
        audit("purge", true, "updatedBefore", cutoff, "limit", effectiveLimit, "deleted", deleted);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updatedBefore", cutoff.toString());
        result.put("deleted", deleted);
        return result;
    }

    private static String operator() {
        String userId = RequestContext.userId();
        return userId == null || userId.isBlank() ? "unknown" : userId;
    }

    private static ReliableMessageStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return ReliableMessageStatus.DEAD_LETTER;
        }
        return ReliableMessageStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
    }

    private static int normalizeLimit(Integer limit, int defaultValue) {
        if (limit == null || limit <= 0) {
            return defaultValue;
        }
        return Math.min(limit, MAX_LIMIT);
    }

    private static Map<String, Object> toSummary(ReliableMessage message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("messageId", message.message().messageId());
        map.put("topic", message.message().topic());
        map.put("tag", message.message().tag());
        map.put("status", message.status().name());
        map.put("retryTimes", message.retryTimes());
        map.put("nextRetryAt", message.nextRetryAt());
        map.put("lastError", message.lastError());
        map.put("createdAt", message.createdAt());
        map.put("updatedAt", message.updatedAt());
        return map;
    }

    /**
     * 设置运维操作审计出口；未设置时只保留 WARN 日志。
     *
     * @param auditRecorder 审计出口，为 {@code null} 时恢复为空实现
     * @return 当前端点
     * @since 4.4.0
     */
    public OutboxOpsEndpoint setOpsAuditRecorder(OpsAuditRecorder auditRecorder) {
        this.auditRecorder = auditRecorder == null ? OpsAuditRecorder.noop() : auditRecorder;
        return this;
    }

    private void audit(String action, boolean accepted, Object... keyValues) {
        OpsAuditRecorder.recordQuietly(auditRecorder,
                OpsAuditEvent.ofCurrentRequest("chaosMqOutboxOps", action, accepted, OpsAuditEvent.details(keyValues)));
    }
}
