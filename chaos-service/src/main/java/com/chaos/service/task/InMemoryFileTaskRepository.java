package com.chaos.service.task;

import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单进程内存文件任务存储，只用于开发和测试：重启后任务记录丢失，多实例时用户可能查不到另一实例上的任务。
 *
 * @author Michael
 * @since 1.0.0
 */
public class InMemoryFileTaskRepository implements FileTaskRepository {

    private final Map<String, FileTask> tasks = new ConcurrentHashMap<>();

    @Override
    public void save(FileTask task) {
        tasks.put(task.taskId(), task);
    }

    @Override
    public boolean saveIfStatus(FileTask task, FileTaskStatus expected) {
        boolean[] updated = new boolean[1];
        tasks.computeIfPresent(task.taskId(), (id, current) -> {
            if (current.status() != expected) {
                return current;
            }
            updated[0] = true;
            return task;
        });
        return updated[0];
    }

    @Override
    public Optional<FileTask> findById(String taskId) {
        return Optional.ofNullable(tasks.get(taskId));
    }

    @Override
    public int failStale(Instant staleBefore, String message, Instant now) {
        return failStale(staleBefore, staleBefore, message, now);
    }

    @Override
    public int failStale(Instant runningStaleBefore, Instant pendingStaleBefore, String message, Instant now) {
        int count = 0;
        for (FileTask task : tasks.values()) {
            boolean staleRunning = task.status() == FileTaskStatus.RUNNING
                    && task.updatedAt().isBefore(runningStaleBefore);
            boolean stalePending = task.status() == FileTaskStatus.PENDING
                    && task.updatedAt().isBefore(pendingStaleBefore);
            if (staleRunning || stalePending) {
                tasks.put(task.taskId(), task.with(FileTaskStatus.FAILED, task.progress(), message, now));
                count++;
            }
        }
        return count;
    }

    @Override
    public int failActiveByInstance(String instanceId, String message, Instant now) {
        if (instanceId == null || instanceId.isBlank()) {
            return 0;
        }
        int count = 0;
        for (FileTask task : tasks.values()) {
            boolean active = task.status() == FileTaskStatus.PENDING || task.status() == FileTaskStatus.RUNNING;
            if (active && instanceId.equals(task.instanceId())) {
                tasks.put(task.taskId(), task.with(FileTaskStatus.FAILED, task.progress(), message, now));
                count++;
            }
        }
        return count;
    }

    @Override
    public PageResult<FileTask> findBySubmitter(String tenantId, String userId, PageQuery page) {
        PageQuery query = page == null ? new PageQuery(1, 20) : page;
        String normalizedTenant = normalizeBlank(tenantId);
        String normalizedUser = normalizeBlank(userId);
        List<FileTask> matched = tasks.values().stream()
                .filter(task -> Objects.equals(normalizeBlank(task.tenantId()), normalizedTenant)
                        && Objects.equals(normalizeBlank(task.ownerId()), normalizedUser))
                .sorted(Comparator.comparing(FileTask::createdAt).reversed()
                        .thenComparing(Comparator.comparing(FileTask::taskId).reversed()))
                .toList();
        return slice(matched, query);
    }

    @Override
    public PageResult<FileTask> findByStatus(FileTaskStatus status, PageQuery page) {
        PageQuery query = page == null ? new PageQuery(1, 20) : page;
        List<FileTask> matched = tasks.values().stream()
                .filter(task -> status == null || task.status() == status)
                .sorted(Comparator.comparing(FileTask::updatedAt).reversed()
                        .thenComparing(Comparator.comparing(FileTask::taskId).reversed()))
                .toList();
        return slice(matched, query);
    }

    @Override
    public List<FileTask> findExpiredBefore(Instant updatedBefore, int limit) {
        if (updatedBefore == null || limit <= 0) {
            return List.of();
        }
        return tasks.values().stream()
                .filter(task -> (task.status() == FileTaskStatus.SUCCEEDED || task.status() == FileTaskStatus.FAILED)
                        && task.updatedAt().isBefore(updatedBefore))
                .sorted(Comparator.comparing(FileTask::updatedAt))
                .limit(limit)
                .toList();
    }

    @Override
    public int deleteById(String taskId) {
        if (taskId == null) {
            return 0;
        }
        java.util.concurrent.atomic.AtomicBoolean deleted = new java.util.concurrent.atomic.AtomicBoolean(false);
        tasks.computeIfPresent(taskId, (id, current) -> {
            if (current.status() == FileTaskStatus.SUCCEEDED || current.status() == FileTaskStatus.FAILED) {
                deleted.set(true);
                return null;
            }
            return current;
        });
        return deleted.get() ? 1 : 0;
    }

    private static PageResult<FileTask> slice(List<FileTask> all, PageQuery query) {
        int total = all.size();
        int from = (int) Math.min(query.offset(), total);
        int to = (int) Math.min((long) from + query.pageSize(), total);
        return new PageResult<>(all.subList(from, to), total, query.pageNo(), query.pageSize());
    }

    private static String normalizeBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
