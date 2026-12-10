package com.chaos.process;

import com.chaos.core.annotation.Beta;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 流程数据存储。只负责读写，流转规则全部在 {@link DefaultProcessEngine} 中。
 *
 * <p>实现要求：</p>
 * <ul>
 *     <li>{@link #inTransaction(Supplier)} 中的全部写入原子生效，抛出异常时全部回滚；</li>
 *     <li>{@code update*} 方法按版本号条件更新，版本不匹配返回 {@code false}；</li>
 *     <li>{@link #insertInstance(ProcessInstance)} 保证同一租户、流程、业务类型、业务 ID 只有一个未结束的实例，
 *     冲突时返回 {@code false}。</li>
 * </ul>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface ProcessStore {

    /**
     * 在一个事务中执行。
     *
     * @param work 工作
     * @param <T> 结果类型
     * @return 结果
     */
    <T> T inTransaction(Supplier<T> work);

    /**
     * 查询指定版本的定义。
     *
     * @param tenantId 租户；{@code null} 表示共享定义
     * @param code 编码
     * @param version 版本
     * @return 定义
     */
    Optional<ProcessDefinition> findDefinition(String tenantId, String code, int version);

    /**
     * 查询最新版本的定义：先找租户专属定义，没有时找共享定义。
     *
     * @param tenantId 租户
     * @param code 编码
     * @return 定义
     */
    Optional<ProcessDefinition> findLatestDefinition(String tenantId, String code);

    /**
     * 保存定义。
     *
     * @param definition 定义
     */
    void insertDefinition(ProcessDefinition definition);

    /**
     * 新增实例。
     *
     * @param instance 实例
     * @return 业务对象已有未结束实例时返回 {@code false}
     */
    boolean insertInstance(ProcessInstance instance);

    /**
     * 按版本更新实例。
     *
     * @param instance 新状态
     * @param expectedVersion 期望的当前版本
     * @return 版本匹配并更新成功时返回 {@code true}
     */
    boolean updateInstance(ProcessInstance instance, long expectedVersion);

    /**
     * 查询实例。
     *
     * @param instanceId 实例
     * @return 实例
     */
    Optional<ProcessInstance> findInstance(String instanceId);

    /**
     * 新增任务。
     *
     * @param task 任务
     */
    void insertTask(ProcessTask task);

    /**
     * 按版本更新任务。
     *
     * @param task 新状态
     * @param expectedVersion 期望的当前版本
     * @return 版本匹配并更新成功时返回 {@code true}
     */
    boolean updateTask(ProcessTask task, long expectedVersion);

    /**
     * 查询任务。
     *
     * @param taskId 任务
     * @return 任务
     */
    Optional<ProcessTask> findTask(String taskId);

    /**
     * 查询实例的未完成任务，按创建时间升序。
     *
     * @param instanceId 实例
     * @return 任务
     */
    List<ProcessTask> findActiveTasks(String instanceId);

    /**
     * 查询会签分组内的全部任务。
     *
     * @param groupId 分组
     * @return 任务
     */
    List<ProcessTask> findGroupTasks(String groupId);

    /**
     * 待办：指派给用户且租约有效的已领取任务，以及候选人或候选角色匹配、可领取的任务（待领取或租约已过期）。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param roleCodes 角色
     * @param now 当前时间，用于判断租约
     * @param page 分页
     * @return 任务，按创建时间倒序
     */
    PageResult<ProcessTask> findTodoTasks(String tenantId, String userId, Set<String> roleCodes, Instant now,
            PageQuery page);

    /**
     * 已办：用户办理完成的任务。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param page 分页
     * @return 任务，按办理时间倒序
     */
    PageResult<ProcessTask> findDoneTasks(String tenantId, String userId, PageQuery page);

    /**
     * 用户发起的实例。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param page 分页
     * @return 实例，按发起时间倒序
     */
    PageResult<ProcessInstance> findStartedInstances(String tenantId, String userId, PageQuery page);

    /**
     * 超过办理时限且尚未标记的未完成任务。
     *
     * @param now 当前时间
     * @param limit 最多条数
     * @return 任务
     */
    List<ProcessTask> findOverdueCandidates(Instant now, int limit);

    /**
     * 追加流转历史。
     *
     * @param activity 记录
     */
    void insertActivity(ProcessActivity activity);

    /**
     * 查询流转历史。
     *
     * @param instanceId 实例
     * @return 记录，按时间升序
     */
    List<ProcessActivity> findActivities(String instanceId);

    /**
     * 查询幂等请求记录。
     *
     * @param tenantId 租户
     * @param requestId 请求号
     * @return 记录
     */
    Optional<ProcessRequest> findRequest(String tenantId, String requestId);

    /**
     * 保存幂等请求记录；同一租户下请求号已存在时抛出 {@link com.chaos.process.ProcessException}（{@code PROCESS_REQUEST_CONFLICT}）。
     *
     * @param request 记录
     */
    void insertRequest(ProcessRequest request);

    /**
     * 分批清理已完结（{@code COMPLETED} / {@code CANCELLED}）且结束时间早于 {@code before} 的流程实例、
     * 关联任务、候选人、流转历史及幂等请求指纹记录。
     *
     * @param before 结束时间截止阈值
     * @param limit 单批最多清理的流程实例数
     * @return 实际清理的流程实例数
     */
    default int purgeCompletedBefore(Instant before, int limit) {
        return 0;
    }

    /**
     * 幂等请求记录。
     *
     * @param tenantId 租户
     * @param requestId 请求号
     * @param type 操作类型（START / COMPLETE）
     * @param entityId 结果实体 ID（实例或任务）
     * @param fingerprint 命令指纹，同一请求号重放时必须一致
     */
    record ProcessRequest(String tenantId, String requestId, String type, String entityId, String fingerprint) {
    }
}
