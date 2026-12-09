package com.chaos.service.task;

import com.chaos.core.annotation.Beta;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 文件任务存储。框架提供 {@link InMemoryFileTaskRepository}（仅开发）与 {@link JdbcFileTaskRepository}。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface FileTaskRepository {

    /**
     * 新增或更新任务。
     *
     * @param task 任务
     */
    void save(FileTask task);

    /**
     * 只有当前状态等于 {@code expected} 时才更新任务，用于状态转换（例如 {@code PENDING → RUNNING}）。
     *
     * <p>超时扫描可能已经把排队过久的任务标记为失败，用户随后会重新提交；原任务这时才轮到执行的话必须放弃，
     * 否则同一批数据会被导入两次。默认实现先读后写，不是原子的，自定义实现应覆盖为条件更新。</p>
     *
     * @param task 新的任务状态
     * @param expected 期望的当前状态
     * @return 是否更新成功
     */
    default boolean saveIfStatus(FileTask task, FileTaskStatus expected) {
        Optional<FileTask> current = findById(task.taskId());
        if (current.isEmpty() || current.get().status() != expected) {
            return false;
        }
        save(task);
        return true;
    }

    /**
     * 按 ID 查询。
     *
     * @param taskId 任务 ID
     * @return 任务
     */
    Optional<FileTask> findById(String taskId);

    /**
     * 把长时间未更新的 {@link FileTaskStatus#PENDING} / {@link FileTaskStatus#RUNNING} 任务标记为失败。
     *
     * @param staleBefore 最近更新时间早于该时刻的任务视为已中断
     * @param message 失败原因
     * @param now 更新时间
     * @return 标记的任务数
     */
    int failStale(Instant staleBefore, String message, Instant now);

    /**
     * 按执行中与排队中分别判定超时阈值，避免滚动重启或高峰排队时误杀其他实例刚入队的 {@link FileTaskStatus#PENDING} 任务。
     *
     * @param runningStaleBefore {@link FileTaskStatus#RUNNING} 最近更新时间早于该时刻视为已中断
     * @param pendingStaleBefore {@link FileTaskStatus#PENDING} 最近更新时间早于该时刻视为排队超时中断
     * @param message 失败原因
     * @param now 更新时间
     * @return 标记的任务数
     */
    default int failStale(Instant runningStaleBefore, Instant pendingStaleBefore, String message, Instant now) {
        return failStale(runningStaleBefore, message, now);
    }

    /**
     * 将指定实例上仍处于 {@link FileTaskStatus#PENDING} 或 {@link FileTaskStatus#RUNNING} 的遗留任务标记为失败。
     *
     * @param instanceId 实例标识
     * @param message 失败原因
     * @param now 更新时间
     * @return 标记的任务数
     */
    default int failActiveByInstance(String instanceId, String message, Instant now) {
        return 0;
    }

    /**
     * 按提交人（租户 + 用户）分页查询任务，按提交时间倒序返回。
     *
     * @param tenantId 租户标识，可为 {@code null} 或空字符串
     * @param userId 提交人用户 ID
     * @param page 分页参数
     * @return 分页结果
     */
    default PageResult<FileTask> findBySubmitter(String tenantId, String userId, PageQuery page) {
        return PageResult.empty(page == null ? new PageQuery(1, 20) : page);
    }

    /**
     * 按状态分页查询任务（供运维排查使用）。
     *
     * @param status 任务状态；为 {@code null} 时查询全部状态
     * @param page 分页参数
     * @return 分页结果
     */
    default PageResult<FileTask> findByStatus(FileTaskStatus status, PageQuery page) {
        return PageResult.empty(page == null ? new PageQuery(1, 20) : page);
    }

    /**
     * 查询已进入终态（{@link FileTaskStatus#SUCCEEDED} / {@link FileTaskStatus#FAILED}）且更新时间早于指定时刻的过期任务。
     *
     * @param updatedBefore 过期时间上限
     * @param limit 单批最大条数
     * @return 过期终态任务列表
     */
    default List<FileTask> findExpiredBefore(Instant updatedBefore, int limit) {
        return List.of();
    }

    /**
     * 删除指定的终态任务记录。
     *
     * @param taskId 任务 ID
     * @return 删除行数
     */
    default int deleteById(String taskId) {
        return 0;
    }
}
