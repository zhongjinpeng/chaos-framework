package com.chaos.service.task.actuate;

import com.chaos.core.context.RequestContext;
import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.service.task.FileTask;
import com.chaos.service.task.FileTaskService;
import com.chaos.service.task.FileTaskStatus;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.jspecify.annotations.Nullable;

/**
 * 异步文件任务可选运维查询与维护端点（{@code /actuator/chaosFileTasks}）。
 *
 * <p>默认不启用，仅在显式配置 {@code chaos.service.file-task.ops-endpoint.enabled=true} 时注册。
 * 支持按状态或提交人分页检索任务，以及手工触发僵死任务回收（{@code sweep}）或过期终态文件清理（{@code purge}）。</p>
 *
 * <p>维护动作不区分租户，{@code purge} 会删除任务记录和对象存储里的结果文件：每次调用都会打一条 WARN 日志
 * （含操作人与结果）。保留期取自配置 {@code chaos.service.file-task.retention}，调用方不能缩短。
 * 开启该端点时应把它放在独立的管理端口并单独授权。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Endpoint(id = "chaosFileTasks")
public class FileTaskOpsEndpoint {

    private static final Logger log = LoggerFactory.getLogger(FileTaskOpsEndpoint.class);

    private final FileTaskService fileTaskService;

    private final Duration runningStaleAfter;

    private final Duration pendingStaleAfter;

    private final Duration retention;

    private final int defaultCleanupBatchSize;

    /**
     * 创建运维端点。
     *
     * @param fileTaskService 异步文件任务服务
     * @param runningStaleAfter RUNNING 任务僵死判定时长
     * @param pendingStaleAfter PENDING 任务排队超时判定时长
     * @param retention 终态任务保留时长
     * @param defaultCleanupBatchSize 默认单批清理条数
     */
    public FileTaskOpsEndpoint(
            FileTaskService fileTaskService,
            Duration runningStaleAfter,
            Duration pendingStaleAfter,
            Duration retention,
            int defaultCleanupBatchSize) {
        this.fileTaskService = Objects.requireNonNull(fileTaskService, "fileTaskService must not be null");
        this.runningStaleAfter = Objects.requireNonNull(runningStaleAfter, "runningStaleAfter must not be null");
        this.pendingStaleAfter = Objects.requireNonNull(pendingStaleAfter, "pendingStaleAfter must not be null");
        this.retention = Objects.requireNonNull(retention, "retention must not be null");
        this.defaultCleanupBatchSize = Math.max(1, defaultCleanupBatchSize);
    }

    /**
     * 分页查询异步文件任务。
     *
     * @param status 可选状态过滤（{@code PENDING} / {@code RUNNING} / {@code SUCCEEDED} / {@code FAILED}）
     * @param tenantId 按提交人查询时的租户标识
     * @param ownerId 按提交人查询时的用户标识
     * @param pageNo 页码（从 1 开始）
     * @param pageSize 每页条数
     * @return 分页结果摘要
     */
    @ReadOperation
    public Map<String, Object> query(
            @Nullable String status,
            @Nullable String tenantId,
            @Nullable String ownerId,
            @Nullable Integer pageNo,
            @Nullable Integer pageSize) {
        PageQuery pageQuery = new PageQuery(pageNo == null ? 1 : pageNo, pageSize == null ? 20 : pageSize);
        PageResult<FileTask> page;
        if (ownerId != null && !ownerId.isBlank()) {
            page = fileTaskService.findBySubmitter(tenantId, ownerId.trim(), pageQuery);
        } else {
            FileTaskStatus parsedStatus = (status == null || status.isBlank())
                    ? null
                    : FileTaskStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
            page = fileTaskService.findByStatus(parsedStatus, pageQuery);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("instanceId", fileTaskService.instanceId());
        response.put("total", page.total());
        response.put("pageNo", page.pageNo());
        response.put("pageSize", page.pageSize());
        response.put("records", page.records());
        return response;
    }

    private volatile OpsAuditRecorder auditRecorder = OpsAuditRecorder.noop();

    /**
     * 执行运维维护动作。
     *
     * @param action 动作类型：{@code sweep}（回收超时中断任务）或 {@code purge}（清理过期终态任务与对象存储文件）
     * @param limit {@code purge} 动作的单批清理上限
     * @return 执行结果
     */
    @WriteOperation
    public Map<String, Object> maintain(@Nullable String action, @Nullable Integer limit) {
        String normalizedAction = (action == null || action.isBlank())
                ? "sweep"
                : action.trim().toLowerCase(Locale.ROOT);
        int affected;
        switch (normalizedAction) {
            case "sweep" -> affected = fileTaskService.failInterrupted(runningStaleAfter, pendingStaleAfter);
            case "purge" -> affected = fileTaskService.purgeExpired(
                    retention,
                    (limit == null || limit <= 0) ? defaultCleanupBatchSize : limit);
            default -> throw new IllegalArgumentException(
                    "Unsupported file task ops action: " + action + " (expected 'sweep' or 'purge')");
        }
        String userId = RequestContext.userId();
        log.warn("Ops endpoint chaosFileTasks ran maintenance: action={}, limit={}, affected={}, operator={}",
                normalizedAction, limit, affected, userId == null || userId.isBlank() ? "unknown" : userId);
        audit(normalizedAction, true, "limit", limit, "affected", affected);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("action", normalizedAction);
        response.put("affected", affected);
        return response;
    }

    /**
     * 设置运维操作审计出口；未设置时只保留 WARN 日志。
     *
     * @param auditRecorder 审计出口，为 {@code null} 时恢复为空实现
     * @return 当前端点
     * @since 4.4.0
     */
    public FileTaskOpsEndpoint setOpsAuditRecorder(OpsAuditRecorder auditRecorder) {
        this.auditRecorder = auditRecorder == null ? OpsAuditRecorder.noop() : auditRecorder;
        return this;
    }

    private void audit(String action, boolean accepted, Object... keyValues) {
        OpsAuditRecorder.recordQuietly(auditRecorder,
                OpsAuditEvent.ofCurrentRequest("chaosFileTasks", action, accepted, OpsAuditEvent.details(keyValues)));
    }
}
