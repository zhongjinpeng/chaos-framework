package com.chaos.process;

import com.chaos.core.annotation.Beta;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * 流程节点。
 *
 * <p>用静态工厂创建：{@link #start(String)}、{@link #userTask(String, Set, Set)}、{@link #serviceTask(String, String)}、
 * {@link #gateway(String)}、{@link #end(String)}；用户任务的可选项通过 {@code with*} 方法设置。</p>
 *
 * @param key 节点标识，定义内唯一
 * @param type 节点类型
 * @param name 展示名称，可为 {@code null}
 * @param candidateUserIds 候选用户（用户任务）
 * @param candidateRoleCodes 候选角色（用户任务）
 * @param claimLease 领取后的租约，过期后其他候选人可重新领取；{@code null} 表示不过期（用户任务）
 * @param dueIn 任务办理时限，超时后发出超时事件；{@code null} 表示无时限（用户任务）
 * @param multiInstance 会签配置；{@code null} 表示单人任务（用户任务）
 * @param serviceTask 服务任务名称，对应 {@link ProcessServiceTask#name()}（服务任务）
 * @param timeoutPolicy 任务超时后的自动处置策略；{@code null} 表示仅标记并发事件（用户任务）
 * @param writableVariables 办理任务时允许写入的流程变量名白名单（用户任务）；{@code null} 表示未声明，
 *        按引擎的严格模式决定是否允许写入，空集合表示不允许写入任何变量。见 {@link #withWritableVariables(Set)}
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessNode(
        String key,
        ProcessNodeType type,
        String name,
        Set<String> candidateUserIds,
        Set<String> candidateRoleCodes,
        Duration claimLease,
        Duration dueIn,
        MultiInstance multiInstance,
        String serviceTask,
        ProcessTimeoutPolicy timeoutPolicy,
        Set<String> writableVariables) {

    /**
     * 创建未声明可写变量的节点。
     *
     * @param key 节点标识
     * @param type 节点类型
     * @param name 展示名称
     * @param candidateUserIds 候选用户
     * @param candidateRoleCodes 候选角色
     * @param claimLease 领取租约
     * @param dueIn 办理时限
     * @param multiInstance 会签配置
     * @param serviceTask 服务任务名称
     * @param timeoutPolicy 超时策略
     */
    public ProcessNode(String key, ProcessNodeType type, String name, Set<String> candidateUserIds,
            Set<String> candidateRoleCodes, Duration claimLease, Duration dueIn, MultiInstance multiInstance,
            String serviceTask, ProcessTimeoutPolicy timeoutPolicy) {
        this(key, type, name, candidateUserIds, candidateRoleCodes, claimLease, dueIn, multiInstance, serviceTask,
                timeoutPolicy, null);
    }

    /**
     * 创建只有标识和类型的节点。
     *
     * @param key 节点标识
     * @param type 节点类型
     */
    public ProcessNode(String key, ProcessNodeType type) {
        this(key, type, null, Set.of(), Set.of(), null, null, null, null, null, null);
    }

    /**
     * 校验节点配置与类型匹配。
     */
    public ProcessNode {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Process node key must not be blank");
        }
        Objects.requireNonNull(type, "type must not be null");
        candidateUserIds = candidateUserIds == null ? Set.of() : Set.copyOf(candidateUserIds);
        candidateRoleCodes = candidateRoleCodes == null ? Set.of() : Set.copyOf(candidateRoleCodes);
        boolean userTask = type == ProcessNodeType.USER_TASK;
        if (!userTask && (!candidateUserIds.isEmpty() || !candidateRoleCodes.isEmpty() || claimLease != null
                || dueIn != null || multiInstance != null || timeoutPolicy != null || writableVariables != null)) {
            throw new IllegalArgumentException("Task assignment options can only be configured for USER_TASK nodes: " + key);
        }
        if (claimLease != null && (claimLease.isZero() || claimLease.isNegative())) {
            throw new IllegalArgumentException("Claim lease must be positive: " + key);
        }
        if (dueIn != null && (dueIn.isZero() || dueIn.isNegative())) {
            throw new IllegalArgumentException("Due duration must be positive: " + key);
        }
        if (multiInstance != null && claimLease != null) {
            throw new IllegalArgumentException("Multi-instance tasks are assigned directly and cannot use a claim lease: " + key);
        }
        if (type == ProcessNodeType.SERVICE_TASK && (serviceTask == null || serviceTask.isBlank())) {
            throw new IllegalArgumentException("SERVICE_TASK node must name its service task: " + key);
        }
        if (type != ProcessNodeType.SERVICE_TASK && serviceTask != null) {
            throw new IllegalArgumentException("Only SERVICE_TASK nodes can name a service task: " + key);
        }
        if (writableVariables != null) {
            for (String variable : writableVariables) {
                if (variable == null || variable.isBlank()) {
                    throw new IllegalArgumentException("Writable variable names must not be blank: " + key);
                }
            }
            writableVariables = Set.copyOf(writableVariables);
        }
    }

    /**
     * 开始节点。
     *
     * @param key 节点标识
     * @return 节点
     */
    public static ProcessNode start(String key) {
        return new ProcessNode(key, ProcessNodeType.START);
    }

    /**
     * 结束节点。
     *
     * @param key 节点标识，建议体现结果，如 {@code approved}、{@code rejected}
     * @return 节点
     */
    public static ProcessNode end(String key) {
        return new ProcessNode(key, ProcessNodeType.END);
    }

    /**
     * 排他网关。
     *
     * @param key 节点标识
     * @return 节点
     */
    public static ProcessNode gateway(String key) {
        return new ProcessNode(key, ProcessNodeType.EXCLUSIVE_GATEWAY);
    }

    /**
     * 服务任务。
     *
     * @param key 节点标识
     * @param serviceTask 服务任务名称
     * @return 节点
     */
    public static ProcessNode serviceTask(String key, String serviceTask) {
        return new ProcessNode(key, ProcessNodeType.SERVICE_TASK, null, Set.of(), Set.of(), null, null, null,
                serviceTask, null);
    }

    /**
     * 用户任务。
     *
     * @param key 节点标识
     * @param candidateUserIds 候选用户
     * @param candidateRoleCodes 候选角色
     * @return 节点
     */
    public static ProcessNode userTask(String key, Set<String> candidateUserIds, Set<String> candidateRoleCodes) {
        return new ProcessNode(key, ProcessNodeType.USER_TASK, null, candidateUserIds, candidateRoleCodes, null, null,
                null, null, null);
    }

    /**
     * 设置展示名称。
     *
     * @param newName 名称
     * @return 新节点
     */
    public ProcessNode withName(String newName) {
        return new ProcessNode(key, type, newName, candidateUserIds, candidateRoleCodes, claimLease, dueIn, multiInstance,
                serviceTask, timeoutPolicy, writableVariables);
    }

    /**
     * 设置领取租约。
     *
     * @param lease 租约
     * @return 新节点
     */
    public ProcessNode withClaimLease(Duration lease) {
        return new ProcessNode(key, type, name, candidateUserIds, candidateRoleCodes, lease, dueIn, multiInstance,
                serviceTask, timeoutPolicy, writableVariables);
    }

    /**
     * 设置办理时限。
     *
     * @param due 时限
     * @return 新节点
     */
    public ProcessNode withDueIn(Duration due) {
        return new ProcessNode(key, type, name, candidateUserIds, candidateRoleCodes, claimLease, due, multiInstance,
                serviceTask, timeoutPolicy, writableVariables);
    }

    /**
     * 设置会签。
     *
     * @param config 会签配置
     * @return 新节点
     */
    public ProcessNode withMultiInstance(MultiInstance config) {
        return new ProcessNode(key, type, name, candidateUserIds, candidateRoleCodes, claimLease, dueIn, config,
                serviceTask, timeoutPolicy, writableVariables);
    }

    /**
     * 设置超时自动处置策略。
     *
     * @param policy 超时策略
     * @return 新节点
     */
    public ProcessNode withTimeoutPolicy(ProcessTimeoutPolicy policy) {
        return new ProcessNode(key, type, name, candidateUserIds, candidateRoleCodes, claimLease, dueIn, multiInstance,
                serviceTask, policy, writableVariables);
    }

    /**
     * 声明办理任务时允许写入的流程变量（白名单）。
     *
     * <p>办理命令携带白名单之外的变量时整个操作被拒绝（{@link ProcessErrorCode#PROCESS_VARIABLE_NOT_WRITABLE}），
     * 不会部分写入。后续网关条件、会签审批人列表依赖的变量（如 {@code amount}、{@code approvers}）
     * 如果不应由办理人修改，就不要放进白名单；办理人只需提交意见、不写变量时传空集合。</p>
     *
     * <p>未声明（{@code null}）时：引擎默认兼容旧行为允许写入任意变量，严格模式下不允许写入任何变量。
     * 白名单是定义内容的一部分，给已注册的版本新增或修改白名单需要提升定义版本号。</p>
     *
     * @param variables 允许写入的变量名；{@code null} 表示未声明
     * @return 新节点
     */
    public ProcessNode withWritableVariables(Set<String> variables) {
        return new ProcessNode(key, type, name, candidateUserIds, candidateRoleCodes, claimLease, dueIn, multiInstance,
                serviceTask, timeoutPolicy, variables);
    }
}
