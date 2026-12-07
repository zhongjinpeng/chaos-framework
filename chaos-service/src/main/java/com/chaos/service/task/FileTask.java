package com.chaos.service.task;

import java.time.Instant;
import java.util.Objects;

/**
 * 异步文件任务（大批量导入、导出）。
 *
 * @param taskId 任务 ID
 * @param taskType 业务类型，如 {@code order-export}
 * @param tenantId 提交人租户
 * @param ownerId 提交人用户 ID；只有提交人能查询和下载
 * @param status 状态
 * @param progress 进度 0–100
 * @param fileName 结果文件名（导出文件或导入错误报告），无结果文件时为 {@code null}
 * @param objectKey 结果文件在对象存储中的 key，无结果文件时为 {@code null}
 * @param message 结果说明或失败原因，可展示给用户
 * @param instanceId 提交并执行该任务的服务节点实例标识，可为 {@code null}
 * @param createdAt 提交时间
 * @param updatedAt 最近更新时间
 * @author Michael
 * @since 1.0.0
 */
public record FileTask(
        String taskId,
        String taskType,
        String tenantId,
        String ownerId,
        FileTaskStatus status,
        int progress,
        String fileName,
        String objectKey,
        String message,
        String instanceId,
        Instant createdAt,
        Instant updatedAt
) {

    /**
     * 说明最大长度，与表字段一致。
     */
    public static final int MAX_MESSAGE_LENGTH = 500;

    /**
     * 校验必填字段。
     */
    public FileTask {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(taskType, "taskType must not be null");
        Objects.requireNonNull(status, "status must not be null");
        progress = Math.max(0, Math.min(100, progress));
        if (message != null && message.length() > MAX_MESSAGE_LENGTH) {
            message = message.substring(0, MAX_MESSAGE_LENGTH);
        }
        if (instanceId != null && instanceId.isBlank()) {
            instanceId = null;
        }
    }

    /**
     * 兼容未指定节点实例标识的 11 参数构造签名。
     */
    public FileTask(
            String taskId,
            String taskType,
            String tenantId,
            String ownerId,
            FileTaskStatus status,
            int progress,
            String fileName,
            String objectKey,
            String message,
            Instant createdAt,
            Instant updatedAt) {
        this(taskId, taskType, tenantId, ownerId, status, progress, fileName, objectKey, message, null,
                createdAt, updatedAt);
    }

    /**
     * 返回状态变更后的副本。
     *
     * @param newStatus 新状态
     * @param newProgress 新进度
     * @param newMessage 新说明
     * @param now 更新时间
     * @return 新任务快照
     */
    public FileTask with(FileTaskStatus newStatus, int newProgress, String newMessage, Instant now) {
        return new FileTask(taskId, taskType, tenantId, ownerId, newStatus, newProgress, fileName, objectKey,
                newMessage, instanceId, createdAt, now);
    }

    /**
     * 返回带结果文件的成功副本。
     *
     * @param resultFileName 结果文件名
     * @param resultObjectKey 对象存储 key
     * @param resultMessage 结果说明
     * @param now 更新时间
     * @return 新任务快照
     */
    public FileTask succeeded(String resultFileName, String resultObjectKey, String resultMessage, Instant now) {
        return new FileTask(taskId, taskType, tenantId, ownerId, FileTaskStatus.SUCCEEDED, 100, resultFileName,
                resultObjectKey, resultMessage, instanceId, createdAt, now);
    }
}
