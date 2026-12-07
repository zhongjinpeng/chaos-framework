package com.chaos.process;

import com.chaos.core.annotation.Beta;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 流程引擎端口。实现为 {@link DefaultProcessEngine}，存储由 {@link ProcessStore} 提供（内存或 JDBC）。
 *
 * <p>所有方法都要求显式传入租户；跨租户访问按“不存在”处理。操作被拒绝时抛出 {@link ProcessException}。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface ProcessEngine {

    /**
     * 注册流程定义。同一租户、编码、版本重复注册相同内容时不做任何事，内容不同时拒绝。
     *
     * @param definition 定义
     */
    void register(ProcessDefinition definition);

    /**
     * 发起流程：使用该编码的最新版本（租户专属定义优先于共享定义）。
     *
     * @param command 发起命令
     * @return 实例
     */
    ProcessInstance start(ProcessInstanceCommand command);

    /**
     * 领取任务。
     *
     * @param command 领取命令
     * @return 领取后的任务
     */
    ProcessTask claim(ProcessTaskClaimCommand command);

    /**
     * 办理任务并推进流程；委派中的任务由被委派人办理时回到委派人。
     *
     * @param command 办理命令
     * @return 办理后的任务
     */
    ProcessTask complete(ProcessTaskCompletionCommand command);

    /**
     * 转办：任务交给目标用户办理。
     *
     * @param command 转办命令
     * @return 转办后的任务
     */
    ProcessTask transfer(ProcessTaskTransferCommand command);

    /**
     * 委派：任务交给目标用户处理，处理后回到原办理人。
     *
     * @param command 委派命令
     * @return 委派后的任务
     */
    ProcessTask delegate(ProcessTaskTransferCommand command);

    /**
     * 发起人撤回流程。
     *
     * @param operation 操作
     * @return 已取消的实例
     */
    ProcessInstance withdraw(ProcessInstanceOperation operation);

    /**
     * 取消流程（管理操作，调用方负责权限校验）。
     *
     * @param operation 操作
     * @return 已取消的实例
     */
    ProcessInstance cancel(ProcessInstanceOperation operation);

    /**
     * 挂起流程。
     *
     * @param operation 操作
     * @return 已挂起的实例
     */
    ProcessInstance suspend(ProcessInstanceOperation operation);

    /**
     * 恢复已挂起的流程。
     *
     * @param operation 操作
     * @return 运行中的实例
     */
    ProcessInstance resume(ProcessInstanceOperation operation);

    /**
     * 查询实例。
     *
     * @param tenantId 租户
     * @param instanceId 实例
     * @return 实例
     */
    ProcessInstance instance(String tenantId, String instanceId);

    /**
     * 查询实例的未完成任务（会签节点有多条）。
     *
     * @param tenantId 租户
     * @param instanceId 实例
     * @return 未完成任务
     */
    List<ProcessTask> activeTasks(String tenantId, String instanceId);

    /**
     * 我的待办：指派给我的任务，以及我（或我的角色）可领取的任务，按创建时间倒序。
     *
     * @param query 查询条件
     * @return 待办
     */
    PageResult<ProcessTask> todoTasks(ProcessTaskQuery query);

    /**
     * 我的已办：我办理过的任务，按办理时间倒序。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param page 分页
     * @return 已办
     */
    PageResult<ProcessTask> doneTasks(String tenantId, String userId, PageQuery page);

    /**
     * 我发起的流程，按发起时间倒序。
     *
     * @param tenantId 租户
     * @param userId 用户
     * @param page 分页
     * @return 实例
     */
    PageResult<ProcessInstance> startedInstances(String tenantId, String userId, PageQuery page);

    /**
     * 实例的流转历史，按时间顺序。
     *
     * @param tenantId 租户
     * @param instanceId 实例
     * @return 历史
     */
    List<ProcessActivity> history(String tenantId, String instanceId);

    /**
     * 标记超过办理时限的任务并发出超时事件，由定时任务调用。多实例并发调用时每个任务只会被标记一次。
     *
     * @param now 当前时间
     * @param limit 本次最多处理的任务数
     * @return 标记的任务数
     */
    int markOverdueTasks(Instant now, int limit);

    /**
     * 分批清理已完结且结束时间早于指定阈值的流程实例及关联任务、历史和幂等请求指纹。
     *
     * @param before 结束时间截止阈值
     * @param limit 单批最多清理的流程实例数
     * @return 实际清理的流程实例数
     */
    default int purgeCompletedBefore(Instant before, int limit) {
        return 0;
    }
}
