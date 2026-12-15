package com.chaos.process;

import com.chaos.core.annotation.Beta;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.ContextSnapshot;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.metrics.ChaosMeterNames;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.metrics.NoopChaosMetrics;
import com.chaos.core.result.PageQuery;
import com.chaos.core.result.PageResult;
import com.chaos.process.event.ProcessCancelledEvent;
import com.chaos.process.event.ProcessCompletedEvent;
import com.chaos.process.event.ProcessEvent;
import com.chaos.process.event.ProcessEventListener;
import com.chaos.process.event.ProcessStartedEvent;
import com.chaos.process.event.ProcessTaskAssignedEvent;
import com.chaos.process.event.ProcessTaskCompletedEvent;
import com.chaos.process.event.ProcessTaskCreatedEvent;
import com.chaos.process.event.ProcessTaskOverdueEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 流程引擎实现：全部流转规则在此，存储交给 {@link ProcessStore}。
 *
 * <p>并发控制：实例上的每次操作都按实例版本号条件更新，同一实例上的并发操作只有一个成功，其余返回
 * {@link ProcessErrorCode#PROCESS_TASK_CONFLICT} / {@link ProcessErrorCode#PROCESS_INSTANCE_CONFLICT}，由调用方刷新后重试。
 * 这保证了会签成员同时办理时不会都认为“还要等别人”而漏掉结果。</p>
 *
 * <p>事件：在同一事务内、状态写入之后同步通知 {@link ProcessEventListener}；监听器抛出异常时整个操作回滚。</p>
 *
 * <p>流程变量写入：办理任务时命令携带的变量只能是节点 {@link ProcessNode#withWritableVariables(Set)} 声明的变量，
 * 否则返回 {@link ProcessErrorCode#PROCESS_VARIABLE_NOT_WRITABLE}。节点未声明时，默认（兼容模式）允许写入任意变量，
 * 严格模式（{@code strictVariableWrites = true}）下不允许写入任何变量。网关条件或会签审批人依赖用户提交数据的定义应声明白名单，
 * 否则办理人可以改写 {@code amount} 等变量绕过审批分支。</p>
 *
 * <p>自动节点（服务任务、排他网关）在触发它的操作中连续执行，最多 {@value #MAX_AUTOMATIC_STEPS} 步，超过视为定义中存在死循环。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public class DefaultProcessEngine implements ProcessEngine {

    private static final System.Logger LOGGER = System.getLogger(DefaultProcessEngine.class.getName());

    private static final int MAX_AUTOMATIC_STEPS = 100;

    private final ProcessStore store;

    private final Clock clock;

    private final ChaosMetrics metrics;

    private final List<ProcessEventListener> listeners;

    private final Map<String, ProcessServiceTask> serviceTasks;

    private final Map<String, ProcessCondition> conditions = new ConcurrentHashMap<>();

    private final boolean strictVariableWrites;

    /**
     * 创建兼容模式的引擎：未声明可写变量的节点允许办理人写入任意流程变量。
     *
     * @param store 存储
     * @param clock 时钟
     * @param metrics 指标，为 {@code null} 时不记录
     * @param listeners 事件监听器
     * @param serviceTasks 服务任务，名称不能重复
     */
    public DefaultProcessEngine(ProcessStore store, Clock clock, ChaosMetrics metrics,
            List<ProcessEventListener> listeners, List<ProcessServiceTask> serviceTasks) {
        this(store, clock, metrics, listeners, serviceTasks, false);
    }

    /**
     * 创建引擎。
     *
     * @param store 存储
     * @param clock 时钟
     * @param metrics 指标，为 {@code null} 时不记录
     * @param listeners 事件监听器
     * @param serviceTasks 服务任务，名称不能重复
     * @param strictVariableWrites 严格模式：为 {@code true} 时未声明 {@link ProcessNode#writableVariables()} 的节点
     *        不允许办理人写入任何流程变量；为 {@code false} 时兼容旧行为，允许写入任意变量
     */
    public DefaultProcessEngine(ProcessStore store, Clock clock, ChaosMetrics metrics,
            List<ProcessEventListener> listeners, List<ProcessServiceTask> serviceTasks, boolean strictVariableWrites) {
        this.strictVariableWrites = strictVariableWrites;
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.metrics = metrics == null ? NoopChaosMetrics.instance() : metrics;
        this.listeners = List.copyOf(listeners == null ? List.of() : listeners);
        this.serviceTasks = (serviceTasks == null ? List.<ProcessServiceTask>of() : serviceTasks).stream()
                .collect(Collectors.toUnmodifiableMap(ProcessServiceTask::name, Function.identity()));
    }

    @Override
    public void register(ProcessDefinition definition) {
        Objects.requireNonNull(definition, "definition must not be null");
        for (ProcessNode node : definition.nodes()) {
            if (node.type() == ProcessNodeType.SERVICE_TASK && !serviceTasks.containsKey(node.serviceTask())) {
                throw new IllegalArgumentException("Service task " + node.serviceTask() + " used by node " + node.key()
                        + " of process " + definition.code() + " is not registered");
            }
            requireCandidates(definition, node);
        }
        try {
            store.inTransaction(() -> {
                if (sameDefinitionRegistered(definition)) {
                    return null;
                }
                store.insertDefinition(definition);
                return null;
            });
        } catch (ProcessException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            // 多个实例同时启动并注册同一个新版本时，后插入的一方撞上主键冲突。冲突方的事务已回滚
            // （PostgreSQL 下事务已不可用），在新事务里重新读取：内容一致视为已注册，否则按定义冲突处理。
            boolean registered;
            try {
                registered = store.inTransaction(() -> sameDefinitionRegistered(definition));
            } catch (ProcessException conflict) {
                throw conflict;
            } catch (RuntimeException rereadFailure) {
                ex.addSuppressed(rereadFailure);
                throw ex;
            }
            if (!registered) {
                throw ex;
            }
        }
    }

    /**
     * 单人用户任务必须配置候选用户或候选角色：没有候选人的任务谁都不能领取，也不会出现在任何人的待办里，
     * 流程会静默卡住；会签节点不使用审批人变量时同样要求候选用户。在注册时（通常是启动期）失败，而不是运行到该节点才暴露。
     */
    private static void requireCandidates(ProcessDefinition definition, ProcessNode node) {
        if (node.type() != ProcessNodeType.USER_TASK) {
            return;
        }
        boolean noCandidates = node.candidateUserIds().isEmpty() && node.candidateRoleCodes().isEmpty();
        if (node.multiInstance() == null && noCandidates) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "流程 " + definition.code() + " v" + definition.version() + " 的用户任务节点 " + node.key()
                            + " 没有配置候选用户或候选角色",
                    "没有候选人的任务任何人都不能领取，也不会进入任何人的待办，流程会停在该节点",
                    "用 ProcessNode.userTask(key, candidateUserIds, candidateRoleCodes) 至少配置一个候选用户或角色，"
                            + "或改为会签节点 withMultiInstance(...) 并提供审批人"));
        }
        if (node.multiInstance() != null && node.multiInstance().assigneesVariable() == null
                && node.candidateUserIds().isEmpty()) {
            throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                    "流程 " + definition.code() + " v" + definition.version() + " 的会签节点 " + node.key()
                            + " 既没有审批人变量也没有候选用户",
                    "会签节点按审批人变量或候选用户创建任务，两者都为空时运行到该节点会抛出 PROCESS_ASSIGNEE_MISSING",
                    "在 MultiInstance 中指定审批人流程变量，或在 userTask(...) 中配置候选用户"));
        }
    }

    /**
     * 同一租户、编码与版本的定义已存在时：内容一致返回 {@code true}，内容不同抛出定义冲突；不存在返回 {@code false}。
     */
    private boolean sameDefinitionRegistered(ProcessDefinition definition) {
        Optional<ProcessDefinition> existing =
                store.findDefinition(definition.tenantId(), definition.code(), definition.version());
        if (existing.isEmpty()) {
            return false;
        }
        if (!existing.get().equals(definition)) {
            throw new ProcessException(ProcessErrorCode.PROCESS_DEFINITION_CONFLICT,
                    definition.code() + " v" + definition.version());
        }
        return true;
    }

    @Override
    public ProcessInstance start(ProcessInstanceCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        requireText(command.tenantId(), "tenantId");
        requireText(command.processCode(), "processCode");
        requireText(command.businessType(), "businessType");
        requireText(command.businessId(), "businessId");
        requireText(command.requestId(), "requestId");
        requireText(command.operatorId(), "operatorId");
        String fingerprint = fingerprint(command.tenantId(), command.processCode(), command.businessType(),
                command.businessId(), command.businessKey(), command.variables(), command.operatorId());
        return store.inTransaction(() -> {
            Optional<ProcessStore.ProcessRequest> replay = store.findRequest(command.tenantId(), command.requestId());
            if (replay.isPresent()) {
                requireSameRequest(replay.get(), "START", fingerprint, ChaosMeterNames.PROCESS_INSTANCES_STARTED);
                record(ChaosMeterNames.PROCESS_INSTANCES_STARTED, "replayed");
                return store.findInstance(replay.get().entityId()).orElseThrow();
            }
            ProcessDefinition definition = store.findLatestDefinition(command.tenantId(), command.processCode())
                    .orElseThrow(() -> new ProcessException(ProcessErrorCode.PROCESS_DEFINITION_NOT_FOUND,
                            command.processCode()));
            Instant now = clock.instant();
            ProcessInstance instance = new ProcessInstance(newId(), command.tenantId(), definition.code(),
                    definition.version(), definition.tenantId() == null, command.businessType(), command.businessId(),
                    command.businessKey(), command.variables(), command.operatorId(), ProcessInstanceStatus.RUNNING,
                    null, null, now, null, 0);
            if (!store.insertInstance(instance)) {
                record(ChaosMeterNames.PROCESS_INSTANCES_STARTED, "conflict");
                throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, "该业务对象已有未结束的流程");
            }
            Context context = new Context(definition, instance, now);
            context.activity(null, null, ProcessActivity.Type.STARTED, command.operatorId(), null, null, null);
            context.event(ProcessStartedEvent::new);
            ProcessNode startNode = definition.nodes().stream()
                    .filter(node -> node.type() == ProcessNodeType.START).findFirst().orElseThrow();
            advance(context, startNode.key(), "START");
            ProcessInstance saved = context.commit();
            store.insertRequest(new ProcessStore.ProcessRequest(command.tenantId(), command.requestId(), "START",
                    saved.id(), fingerprint));
            record(ChaosMeterNames.PROCESS_INSTANCES_STARTED, "started");
            return saved;
        });
    }

    @Override
    public ProcessTask claim(ProcessTaskClaimCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        requireText(command.tenantId(), "tenantId");
        requireText(command.taskId(), "taskId");
        requireText(command.operatorId(), "operatorId");
        return store.inTransaction(() -> {
            ProcessTask task = task(command.tenantId(), command.taskId());
            Context context = runningContext(task.processInstanceId());
            if (task.version() != command.expectedVersion() || task.groupId() != null
                    || !(task.status() == ProcessTaskStatus.READY || task.claimExpired(context.now))) {
                record(ChaosMeterNames.PROCESS_TASKS_CLAIMED, "conflict");
                throw new ProcessException(ProcessErrorCode.PROCESS_TASK_CONFLICT);
            }
            if (!isCandidate(task, command.operatorId(), command.operatorRoleCodes())) {
                record(ChaosMeterNames.PROCESS_TASKS_CLAIMED, "forbidden");
                throw new ProcessException(ProcessErrorCode.PROCESS_TASK_FORBIDDEN);
            }
            ProcessNode node = context.definition.node(task.nodeKey());
            ProcessTask claimed = task.assign(ProcessTaskStatus.CLAIMED, command.operatorId(), null,
                    node.claimLease() == null ? null : context.now.plus(node.claimLease()));
            updateTask(claimed, task.version());
            context.activity(task.id(), task.nodeKey(), ProcessActivity.Type.CLAIMED, command.operatorId(), null,
                    null, null);
            context.commit();
            record(ChaosMeterNames.PROCESS_TASKS_CLAIMED, "claimed");
            return claimed;
        });
    }

    @Override
    public ProcessTask complete(ProcessTaskCompletionCommand command) {
        Objects.requireNonNull(command, "command must not be null");
        requireText(command.tenantId(), "tenantId");
        requireText(command.taskId(), "taskId");
        requireText(command.event(), "event");
        requireText(command.operatorId(), "operatorId");
        requireText(command.requestId(), "requestId");
        String fingerprint = fingerprint(command.taskId(), command.event(), command.operatorId(), command.comment(),
                command.expectedVersion(), command.variables());
        return store.inTransaction(() -> {
            Optional<ProcessStore.ProcessRequest> replay = store.findRequest(command.tenantId(), command.requestId());
            if (replay.isPresent()) {
                requireSameRequest(replay.get(), "COMPLETE", fingerprint, ChaosMeterNames.PROCESS_TASKS_COMPLETED);
                record(ChaosMeterNames.PROCESS_TASKS_COMPLETED, "replayed");
                return store.findTask(replay.get().entityId()).orElseThrow();
            }
            ProcessTask task = task(command.tenantId(), command.taskId());
            Context context = runningContext(task.processInstanceId());
            requireAssignee(task, command.operatorId(), command.expectedVersion(), context.now,
                    ChaosMeterNames.PROCESS_TASKS_COMPLETED);
            requireWritableVariables(context.definition.node(task.nodeKey()), command.variables());
            context.variables.putAll(command.variables());
            ProcessTask result;
            if (task.ownerId() != null) {
                result = resolveDelegation(context, task, command);
            } else {
                result = completeTask(context, task, command);
            }
            context.commit();
            store.insertRequest(new ProcessStore.ProcessRequest(command.tenantId(), command.requestId(), "COMPLETE",
                    task.id(), fingerprint));
            record(ChaosMeterNames.PROCESS_TASKS_COMPLETED, "completed");
            return result;
        });
    }

    @Override
    public ProcessTask transfer(ProcessTaskTransferCommand command) {
        return reassign(command, false);
    }

    @Override
    public ProcessTask delegate(ProcessTaskTransferCommand command) {
        return reassign(command, true);
    }

    @Override
    public ProcessInstance withdraw(ProcessInstanceOperation operation) {
        return terminate(operation, true);
    }

    @Override
    public ProcessInstance cancel(ProcessInstanceOperation operation) {
        return terminate(operation, false);
    }

    @Override
    public ProcessInstance suspend(ProcessInstanceOperation operation) {
        return changeSuspension(operation, ProcessInstanceStatus.RUNNING, ProcessInstanceStatus.SUSPENDED,
                ProcessActivity.Type.SUSPENDED);
    }

    @Override
    public ProcessInstance resume(ProcessInstanceOperation operation) {
        ProcessInstance resumed = changeSuspension(operation, ProcessInstanceStatus.SUSPENDED,
                ProcessInstanceStatus.RUNNING, ProcessActivity.Type.RESUMED);
        return applyPendingTimeoutPolicies(resumed);
    }

    /**
     * 恢复后补执行挂起期间到期任务的超时策略。
     *
     * <p>挂起期间到期的任务已被标记超时，但策略只对运行中的实例生效；而超时扫描只处理未标记超时的任务，
     * 恢复后不再补执行就会永远停在超时状态。仍处于活动状态且已标记超时的任务即策略尚未生效
     * （自动取消/自动完成会结束任务，自动转交会清除超时标记）。每个任务单独事务执行，
     * 失败只记录日志，不影响恢复本身和其它任务。</p>
     */
    private ProcessInstance applyPendingTimeoutPolicies(ProcessInstance resumed) {
        ProcessInstance current = resumed;
        for (ProcessTask candidate : store.findActiveTasks(resumed.id())) {
            if (!candidate.overdue()) {
                continue;
            }
            try {
                current = store.inTransaction(() -> {
                    ProcessInstance instance = store.findInstance(resumed.id()).orElseThrow();
                    ProcessTask task = store.findTask(candidate.id()).orElse(null);
                    if (instance.status() == ProcessInstanceStatus.RUNNING && task != null
                            && task.status().active() && task.overdue()) {
                        applyTimeoutPolicy(instance, task, clock.instant());
                        return store.findInstance(resumed.id()).orElseThrow();
                    }
                    return instance;
                });
            } catch (RuntimeException ex) {
                LOGGER.log(System.Logger.Level.ERROR, "Timeout policy failed for overdue process task "
                        + candidate.id() + " after resuming instance " + resumed.id()
                        + ", the task stays overdue and needs manual handling", ex);
            }
        }
        return current;
    }

    @Override
    public ProcessInstance instance(String tenantId, String instanceId) {
        return instanceOf(tenantId, instanceId);
    }

    @Override
    public List<ProcessTask> activeTasks(String tenantId, String instanceId) {
        instanceOf(tenantId, instanceId);
        return store.findActiveTasks(instanceId);
    }

    @Override
    public PageResult<ProcessTask> todoTasks(ProcessTaskQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        requireText(query.tenantId(), "tenantId");
        requireText(query.userId(), "userId");
        return store.findTodoTasks(query.tenantId(), query.userId(), query.roleCodes(), clock.instant(), query.page());
    }

    @Override
    public PageResult<ProcessTask> doneTasks(String tenantId, String userId, PageQuery page) {
        requireText(tenantId, "tenantId");
        requireText(userId, "userId");
        return store.findDoneTasks(tenantId, userId, page == null ? new PageQuery(1, 20) : page);
    }

    @Override
    public PageResult<ProcessInstance> startedInstances(String tenantId, String userId, PageQuery page) {
        requireText(tenantId, "tenantId");
        requireText(userId, "userId");
        return store.findStartedInstances(tenantId, userId, page == null ? new PageQuery(1, 20) : page);
    }

    @Override
    public List<ProcessActivity> history(String tenantId, String instanceId) {
        instanceOf(tenantId, instanceId);
        return store.findActivities(instanceId);
    }

    @Override
    public int markOverdueTasks(Instant now, int limit) {
        int marked = 0;
        for (ProcessTask candidate : store.findOverdueCandidates(now, Math.max(limit, 1))) {
            // 逐个任务隔离全部线程上下文（租户、数据权限等）：超时策略会执行服务任务和监听器，
            // 上一个任务残留的上下文不能带到下一个租户的任务里。
            ContextSnapshot previousContext = ContextPropagation.capture();
            try {
                ContextPropagation.clearAll();
                RequestContext.setTenantId(candidate.tenantId());
                boolean updated;
                try {
                    updated = store.inTransaction(() -> markOverdue(candidate.id(), now, true));
                } catch (RuntimeException ex) {
                    // 超时策略（自动完成会执行服务任务、网关）抛异常时整个事务回滚。这个任务仍是最早到期的候选，
                    // 如果直接抛出，之后每一轮都会卡在它身上，全局的超时标记和事件都停住。
                    // 这里只标记超时、不执行策略，让扫描继续往后走；策略需要人工处理。
                    LOGGER.log(System.Logger.Level.ERROR, "Timeout policy failed for process task "
                            + candidate.id() + ", marking it overdue without applying the policy", ex);
                    try {
                        updated = store.inTransaction(() -> markOverdue(candidate.id(), now, false));
                    } catch (RuntimeException markEx) {
                        LOGGER.log(System.Logger.Level.ERROR,
                                "Failed to mark process task " + candidate.id() + " overdue", markEx);
                        updated = false;
                    }
                }
                if (updated) {
                    marked++;
                }
            } finally {
                ContextPropagation.clearAll();
                ContextPropagation.restore(previousContext);
            }
        }
        return marked;
    }

    private boolean markOverdue(String taskId, Instant now, boolean applyPolicy) {
        ProcessTask task = store.findTask(taskId).orElse(null);
        if (task == null || !task.status().active() || task.overdue() || task.dueAt() == null
                || task.dueAt().isAfter(now)) {
            return false;
        }
        RequestContext.setTenantId(task.tenantId());
        ProcessTask overdue = task.markOverdue();
        if (!store.updateTask(overdue, task.version())) {
            return false;
        }
        ProcessInstance instance = store.findInstance(task.processInstanceId()).orElseThrow();
        store.insertActivity(new ProcessActivity(newId(), task.tenantId(), task.processInstanceId(),
                task.id(), task.nodeKey(), ProcessActivity.Type.OVERDUE, null, null,
                task.assigneeId(), null, now));
        publish(new ProcessTaskOverdueEvent(instance, overdue));
        if (applyPolicy) {
            applyTimeoutPolicy(instance, overdue, now);
        }
        return true;
    }

    @Override
    public int purgeCompletedBefore(Instant before, int limit) {
        Objects.requireNonNull(before, "before must not be null");
        return store.inTransaction(() -> store.purgeCompletedBefore(before, Math.max(limit, 1)));
    }

    private void applyTimeoutPolicy(ProcessInstance instance, ProcessTask overdueTask, Instant now) {
        if (instance.status() != ProcessInstanceStatus.RUNNING) {
            return;
        }
        ProcessDefinition definition = definitionOf(instance);
        ProcessNode node = definition.node(overdueTask.nodeKey());
        ProcessTimeoutPolicy policy = node.timeoutPolicy();
        if (policy == null || policy.action() == ProcessTimeoutAction.NOTIFY_ONLY) {
            return;
        }
        Context context = new Context(definition, instance, now);
        switch (policy.action()) {
            case AUTO_CANCEL -> {
                String cancelReason = policy.reason() == null || policy.reason().isBlank()
                        ? "任务超时自动取消: " + overdueTask.nodeKey()
                        : policy.reason();
                for (ProcessTask activeTask : store.findActiveTasks(instance.id())) {
                    updateTask(activeTask.finish(ProcessTaskStatus.CANCELLED, now, null, cancelReason),
                            activeTask.version());
                }
                context.status = ProcessInstanceStatus.CANCELLED;
                context.endReason = cancelReason;
                context.endedAt = now;
                context.activity(overdueTask.id(), overdueTask.nodeKey(), ProcessActivity.Type.CANCELLED,
                        "SYSTEM", null, null, cancelReason);
                context.event(saved -> new ProcessCancelledEvent(saved, false));
                context.commit();
            }
            case AUTO_COMPLETE -> {
                String operator = overdueTask.assigneeId() != null && !overdueTask.assigneeId().isBlank()
                        ? overdueTask.assigneeId()
                        : "SYSTEM";
                String comment = policy.reason() == null || policy.reason().isBlank()
                        ? "任务超时自动完成"
                        : policy.reason();
                ProcessTaskCompletionCommand autoCommand = new ProcessTaskCompletionCommand(
                        overdueTask.tenantId(),
                        overdueTask.id(),
                        policy.completionEvent(),
                        operator,
                        comment,
                        overdueTask.version(),
                        "overdue-auto-" + overdueTask.id(),
                        Map.of());
                completeTask(context, overdueTask, autoCommand);
                context.commit();
            }
            case AUTO_TRANSFER -> {
                String comment = policy.reason() == null || policy.reason().isBlank()
                        ? "任务超时自动转交"
                        : policy.reason();
                // 清除超时标记并按节点时限重新计时，否则新办理人永远不会再触发超时
                ProcessTask transferred = overdueTask.transferOnTimeout(
                        policy.targetUserId(),
                        node.claimLease() == null ? null : now.plus(node.claimLease()),
                        node.dueIn() == null ? null : now.plus(node.dueIn()));
                updateTask(transferred, overdueTask.version());
                context.activity(overdueTask.id(), overdueTask.nodeKey(), ProcessActivity.Type.TRANSFERRED,
                        "SYSTEM", null, policy.targetUserId(), comment);
                context.event(saved -> new ProcessTaskAssignedEvent(saved, transferred, "SYSTEM", false));
                context.commit();
            }
            default -> {
                // NOTIFY_ONLY already handled above
            }
        }
    }

    private ProcessTask completeTask(Context context, ProcessTask task, ProcessTaskCompletionCommand command) {
        ProcessNode node = context.definition.node(task.nodeKey());
        MultiInstance multiInstance = node.multiInstance();
        boolean validEvent = multiInstance == null
                ? context.definition.outgoing(node.key()).stream().anyMatch(t -> t.event().equals(command.event()))
                : command.event().equals(multiInstance.passEvent()) || command.event().equals(multiInstance.rejectEvent());
        if (!validEvent) {
            throw new ProcessException(ProcessErrorCode.PROCESS_EVENT_INVALID, command.event());
        }
        ProcessTask completed = task.finish(ProcessTaskStatus.COMPLETED, context.now, command.event(), command.comment());
        updateTask(completed, task.version());
        context.activity(task.id(), task.nodeKey(), ProcessActivity.Type.COMPLETED, command.operatorId(),
                command.event(), null, command.comment());
        context.event(instance -> new ProcessTaskCompletedEvent(instance, completed));
        if (multiInstance == null) {
            advance(context, node.key(), command.event());
            return completed;
        }
        List<ProcessTask> group = store.findGroupTasks(task.groupId());
        String outcome = decide(multiInstance, group, command.event());
        if (outcome != null) {
            for (ProcessTask sibling : group) {
                if (sibling.status().active()) {
                    ProcessTask cancelled = sibling.finish(ProcessTaskStatus.CANCELLED, context.now, null, null);
                    updateTask(cancelled, sibling.version());
                    context.activity(sibling.id(), sibling.nodeKey(), ProcessActivity.Type.TASK_CANCELLED, null,
                            outcome, sibling.assigneeId(), "会签结果已确定");
                }
            }
            advance(context, node.key(), outcome);
        }
        return completed;
    }

    /**
     * 汇总会签结果：返回节点结果事件，结果未确定时返回 {@code null}。
     */
    private static String decide(MultiInstance multiInstance, List<ProcessTask> group, String latestEvent) {
        if (multiInstance.rule() == MultiInstance.CompletionRule.ANY) {
            return latestEvent;
        }
        long total = group.size();
        long passed = group.stream().filter(t -> t.status() == ProcessTaskStatus.COMPLETED
                && multiInstance.passEvent().equals(t.completionEvent())).count();
        long rejected = group.stream().filter(t -> t.status() == ProcessTaskStatus.COMPLETED
                && multiInstance.rejectEvent().equals(t.completionEvent())).count();
        if (multiInstance.rule() == MultiInstance.CompletionRule.ALL) {
            if (rejected > 0) {
                return multiInstance.rejectEvent();
            }
            return passed == total ? multiInstance.passEvent() : null;
        }
        double ratio = multiInstance.passRatio();
        if (passed >= Math.ceil(ratio * total - 1e-9)) {
            return multiInstance.passEvent();
        }
        if (total - rejected < Math.ceil(ratio * total - 1e-9)) {
            return multiInstance.rejectEvent();
        }
        return null;
    }

    private ProcessTask resolveDelegation(Context context, ProcessTask task, ProcessTaskCompletionCommand command) {
        ProcessTask returned = task.assign(ProcessTaskStatus.CLAIMED, task.ownerId(), null, null);
        updateTask(returned, task.version());
        context.activity(task.id(), task.nodeKey(), ProcessActivity.Type.RESOLVED, command.operatorId(),
                command.event(), task.ownerId(), command.comment());
        context.event(instance -> new ProcessTaskAssignedEvent(instance, returned, command.operatorId(), false));
        return returned;
    }

    private ProcessTask reassign(ProcessTaskTransferCommand command, boolean delegation) {
        Objects.requireNonNull(command, "command must not be null");
        requireText(command.tenantId(), "tenantId");
        requireText(command.taskId(), "taskId");
        requireText(command.operatorId(), "operatorId");
        requireText(command.targetUserId(), "targetUserId");
        if (command.targetUserId().equals(command.operatorId())) {
            throw new ProcessException(ProcessErrorCode.PROCESS_EVENT_INVALID, "不能转办或委派给自己");
        }
        return store.inTransaction(() -> {
            ProcessTask task = task(command.tenantId(), command.taskId());
            Context context = runningContext(task.processInstanceId());
            requireAssignee(task, command.operatorId(), command.expectedVersion(), context.now, null);
            if (task.ownerId() != null) {
                throw new ProcessException(ProcessErrorCode.PROCESS_TASK_CONFLICT, "委派中的任务不能再转办或委派");
            }
            ProcessTask reassigned = delegation
                    ? task.assign(ProcessTaskStatus.CLAIMED, command.targetUserId(), command.operatorId(), null)
                    : task.assign(ProcessTaskStatus.CLAIMED, command.targetUserId(), null, null);
            updateTask(reassigned, task.version());
            context.activity(task.id(), task.nodeKey(),
                    delegation ? ProcessActivity.Type.DELEGATED : ProcessActivity.Type.TRANSFERRED,
                    command.operatorId(), null, command.targetUserId(), command.comment());
            context.event(instance -> new ProcessTaskAssignedEvent(instance, reassigned, command.operatorId(), delegation));
            context.commit();
            return reassigned;
        });
    }

    private ProcessInstance terminate(ProcessInstanceOperation operation, boolean withdrawal) {
        requireOperation(operation);
        return store.inTransaction(() -> {
            ProcessInstance instance = instanceOf(operation.tenantId(), operation.instanceId());
            if (instance.status().ended()) {
                throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, "流程已结束");
            }
            if (withdrawal && !operation.operatorId().equals(instance.startedBy())) {
                throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_FORBIDDEN);
            }
            Context context = new Context(definitionOf(instance), instance, clock.instant());
            for (ProcessTask task : store.findActiveTasks(instance.id())) {
                updateTask(task.finish(ProcessTaskStatus.CANCELLED, context.now, null, null), task.version());
            }
            context.status = ProcessInstanceStatus.CANCELLED;
            context.endReason = operation.reason();
            context.endedAt = context.now;
            context.activity(null, null, withdrawal ? ProcessActivity.Type.WITHDRAWN : ProcessActivity.Type.CANCELLED,
                    operation.operatorId(), null, null, operation.reason());
            context.event(saved -> new ProcessCancelledEvent(saved, withdrawal));
            return context.commit();
        });
    }

    private ProcessInstance changeSuspension(ProcessInstanceOperation operation, ProcessInstanceStatus from,
            ProcessInstanceStatus to, ProcessActivity.Type type) {
        requireOperation(operation);
        return store.inTransaction(() -> {
            ProcessInstance instance = instanceOf(operation.tenantId(), operation.instanceId());
            if (instance.status() != from) {
                throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, instance.status().name());
            }
            Context context = new Context(definitionOf(instance), instance, clock.instant());
            context.status = to;
            context.activity(null, null, type, operation.operatorId(), null, null, operation.reason());
            return context.commit();
        });
    }

    /**
     * 沿 {@code fromNodeKey} 的 {@code event} 出线前进，连续执行自动节点，直到到达用户任务或结束节点。
     */
    private void advance(Context context, String fromNodeKey, String event) {
        ProcessTransition transition = context.definition.outgoing(fromNodeKey).stream()
                .filter(candidate -> candidate.event().equals(event))
                .findFirst()
                .orElseThrow(() -> new ProcessException(ProcessErrorCode.PROCESS_EVENT_INVALID, event));
        String nodeKey = transition.targetNodeKey();
        for (int step = 0; step < MAX_AUTOMATIC_STEPS; step++) {
            ProcessNode node = context.definition.node(nodeKey);
            switch (node.type()) {
                case END -> {
                    context.status = ProcessInstanceStatus.COMPLETED;
                    context.endNodeKey = node.key();
                    context.endedAt = context.now;
                    context.activity(null, node.key(), ProcessActivity.Type.ENDED, null, null, null, null);
                    context.event(ProcessCompletedEvent::new);
                    return;
                }
                case USER_TASK -> {
                    createTasks(context, node);
                    return;
                }
                case SERVICE_TASK -> {
                    serviceTasks.get(node.serviceTask()).execute(context.snapshot(), context.variables);
                    context.activity(null, node.key(), ProcessActivity.Type.SERVICE_EXECUTED, null, null, null, null);
                    nodeKey = context.definition.outgoing(node.key()).getFirst().targetNodeKey();
                }
                case EXCLUSIVE_GATEWAY -> {
                    ProcessTransition chosen = chooseBranch(context, node);
                    context.activity(null, node.key(), ProcessActivity.Type.BRANCH_SELECTED, null, chosen.event(),
                            null, null);
                    nodeKey = chosen.targetNodeKey();
                }
                default -> throw new IllegalStateException("Unexpected node type " + node.type() + ": " + node.key());
            }
        }
        throw new IllegalStateException("Process " + context.definition.code() + " executed more than "
                + MAX_AUTOMATIC_STEPS + " automatic steps; check the definition for loops without user tasks");
    }

    private ProcessTransition chooseBranch(Context context, ProcessNode gateway) {
        ProcessTransition fallback = null;
        for (ProcessTransition transition : context.definition.outgoing(gateway.key())) {
            if (transition.condition() == null) {
                fallback = transition;
            } else if (conditions.computeIfAbsent(transition.condition(), ProcessCondition::parse)
                    .test(context.variables)) {
                return transition;
            }
        }
        if (fallback == null) {
            throw new ProcessException(ProcessErrorCode.PROCESS_BRANCH_UNMATCHED, gateway.key());
        }
        return fallback;
    }

    private void createTasks(Context context, ProcessNode node) {
        Instant dueAt = node.dueIn() == null ? null : context.now.plus(node.dueIn());
        ProcessInstance instance = context.original;
        if (node.multiInstance() == null) {
            ProcessTask task = new ProcessTask(newId(), instance.id(), node.key(), instance.tenantId(),
                    instance.processCode(), instance.businessType(), instance.businessId(), ProcessTaskStatus.READY,
                    null, null, node.candidateUserIds(), node.candidateRoleCodes(), null, null, dueAt, false,
                    context.now, null, null, null, 0);
            store.insertTask(task);
            context.event(saved -> new ProcessTaskCreatedEvent(saved, task));
            return;
        }
        List<String> assignees = assignees(context, node);
        String groupId = newId();
        for (String assignee : assignees) {
            ProcessTask task = new ProcessTask(newId(), instance.id(), node.key(), instance.tenantId(),
                    instance.processCode(), instance.businessType(), instance.businessId(), ProcessTaskStatus.CLAIMED,
                    assignee, null, Set.of(assignee), Set.of(), groupId, null, dueAt, false, context.now, null, null,
                    null, 0);
            store.insertTask(task);
            context.event(saved -> new ProcessTaskCreatedEvent(saved, task));
        }
    }

    private static List<String> assignees(Context context, ProcessNode node) {
        String variable = node.multiInstance().assigneesVariable();
        Collection<?> source = variable == null ? node.candidateUserIds()
                : context.variables.get(variable) instanceof Collection<?> collection ? collection : List.of();
        List<String> assignees = source.stream().filter(Objects::nonNull).map(String::valueOf)
                .filter(value -> !value.isBlank()).distinct().toList();
        if (assignees.isEmpty()) {
            throw new ProcessException(ProcessErrorCode.PROCESS_ASSIGNEE_MISSING,
                    node.key() + (variable == null ? "" : "（流程变量 " + variable + " 为空或不是列表）"));
        }
        return assignees;
    }

    private void requireAssignee(ProcessTask task, String operatorId, long expectedVersion, Instant now, String metric) {
        if (task.version() != expectedVersion || task.status() != ProcessTaskStatus.CLAIMED || task.claimExpired(now)) {
            if (metric != null) {
                record(metric, "conflict");
            }
            throw new ProcessException(ProcessErrorCode.PROCESS_TASK_CONFLICT);
        }
        if (!operatorId.equals(task.assigneeId())) {
            if (metric != null) {
                record(metric, "conflict");
            }
            throw new ProcessException(ProcessErrorCode.PROCESS_TASK_FORBIDDEN);
        }
    }

    /**
     * 校验办理命令只写入节点允许的流程变量；有任一变量不允许时整个办理被拒绝，不做部分写入。
     * 错误详情只列变量名，不回显变量值。
     */
    private void requireWritableVariables(ProcessNode node, Map<String, Object> variables) {
        if (variables.isEmpty()) {
            return;
        }
        Set<String> writable = node.writableVariables();
        if (writable == null && !strictVariableWrites) {
            return;
        }
        Set<String> allowed = writable == null ? Set.of() : writable;
        List<String> rejected = variables.keySet().stream().filter(name -> !allowed.contains(name)).sorted().toList();
        if (!rejected.isEmpty()) {
            throw new ProcessException(ProcessErrorCode.PROCESS_VARIABLE_NOT_WRITABLE,
                    "节点 " + node.key() + " 不允许写入 " + rejected);
        }
    }

    private Context runningContext(String instanceId) {
        ProcessInstance instance = store.findInstance(instanceId).orElseThrow(
                () -> new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_NOT_FOUND));
        if (instance.status() != ProcessInstanceStatus.RUNNING) {
            throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_CONFLICT,
                    instance.status() == ProcessInstanceStatus.SUSPENDED ? "流程已挂起" : "流程已结束");
        }
        return new Context(definitionOf(instance), instance, clock.instant());
    }

    private ProcessDefinition definitionOf(ProcessInstance instance) {
        return store.findDefinition(instance.sharedDefinition() ? null : instance.tenantId(), instance.processCode(),
                        instance.definitionVersion())
                .orElseThrow(() -> new IllegalStateException("Definition " + instance.processCode() + " v"
                        + instance.definitionVersion() + " of instance " + instance.id() + " no longer exists"));
    }

    private ProcessTask task(String tenantId, String taskId) {
        return store.findTask(taskId).filter(task -> task.tenantId().equals(tenantId))
                .orElseThrow(() -> new ProcessException(ProcessErrorCode.PROCESS_TASK_NOT_FOUND));
    }

    private ProcessInstance instanceOf(String tenantId, String instanceId) {
        requireText(tenantId, "tenantId");
        requireText(instanceId, "instanceId");
        return store.findInstance(instanceId).filter(instance -> instance.tenantId().equals(tenantId))
                .orElseThrow(() -> new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_NOT_FOUND));
    }

    private void updateTask(ProcessTask task, long expectedVersion) {
        if (!store.updateTask(task, expectedVersion)) {
            throw new ProcessException(ProcessErrorCode.PROCESS_TASK_CONFLICT);
        }
    }

    /**
     * 是否为任务候选人。未配置任何候选用户和角色的任务没有人能领取（与待办查询一致），
     * 防止定义漏配候选人时同租户任何用户都能领取并办理、绕过审批。
     */
    private static boolean isCandidate(ProcessTask task, String operatorId, Set<String> roleCodes) {
        return task.candidateUserIds().contains(operatorId)
                || roleCodes.stream().anyMatch(task.candidateRoleCodes()::contains);
    }

    private void requireSameRequest(ProcessStore.ProcessRequest request, String type, String fingerprint, String metric) {
        if (!request.type().equals(type) || !request.fingerprint().equals(fingerprint)) {
            record(metric, "conflict");
            throw new ProcessException(ProcessErrorCode.PROCESS_REQUEST_CONFLICT);
        }
    }

    private void publish(ProcessEvent event) {
        listeners.forEach(listener -> listener.onEvent(event));
    }

    private void record(String name, String outcome) {
        metrics.increment(name, ChaosMeterNames.TAG_OUTCOME, outcome);
    }

    private static void requireOperation(ProcessInstanceOperation operation) {
        Objects.requireNonNull(operation, "operation must not be null");
        requireText(operation.tenantId(), "tenantId");
        requireText(operation.instanceId(), "instanceId");
        requireText(operation.operatorId(), "operatorId");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 命令指纹：Map 按键排序后再拼接，与 JVM 的哈希顺序无关，重启后重放仍能匹配。
     */
    static String fingerprint(Object... parts) {
        StringBuilder builder = new StringBuilder();
        for (Object part : parts) {
            builder.append(canonical(part)).append('\u0001');
        }
        return builder.toString();
    }

    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, String> sorted = new TreeMap<>();
            map.forEach((key, item) -> sorted.put(String.valueOf(key), canonical(item)));
            return sorted.toString();
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(DefaultProcessEngine::canonical).toList().toString();
        }
        return String.valueOf(value);
    }

    /**
     * 一次操作的上下文：累积实例的变化、流转历史与事件，{@link #commit()} 时按实例版本号写回并发布事件。
     */
    private final class Context {

        private final ProcessDefinition definition;

        private final ProcessInstance original;

        private final Instant now;

        private final Map<String, Object> variables;

        private final List<ProcessActivity> activities = new ArrayList<>();

        private final List<Function<ProcessInstance, ProcessEvent>> events = new ArrayList<>();

        private ProcessInstanceStatus status;

        private String endNodeKey;

        private String endReason;

        private Instant endedAt;

        Context(ProcessDefinition definition, ProcessInstance original, Instant now) {
            this.definition = definition;
            this.original = original;
            this.now = now;
            this.variables = new LinkedHashMap<>(original.variables());
            this.status = original.status();
            this.endNodeKey = original.endNodeKey();
            this.endReason = original.endReason();
            this.endedAt = original.endedAt();
        }

        void activity(String taskId, String nodeKey, ProcessActivity.Type type, String operatorId, String event,
                String targetUserId, String comment) {
            activities.add(new ProcessActivity(newId(), original.tenantId(), original.id(), taskId, nodeKey, type,
                    operatorId, event, targetUserId, comment, now));
        }

        void event(Function<ProcessInstance, ProcessEvent> factory) {
            events.add(factory);
        }

        ProcessInstance snapshot() {
            return new ProcessInstance(original.id(), original.tenantId(), original.processCode(),
                    original.definitionVersion(), original.sharedDefinition(), original.businessType(),
                    original.businessId(), original.businessKey(), variables, original.startedBy(), status, endNodeKey,
                    endReason, original.startedAt(), endedAt, original.version() + 1);
        }

        /**
         * 写回实例（版本号 +1）、流转历史，并发布事件。实例版本已变化说明有并发操作，整个操作失败。
         */
        ProcessInstance commit() {
            ProcessInstance saved = snapshot();
            if (!store.updateInstance(saved, original.version())) {
                throw new ProcessException(ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, "流程正在被其他操作处理，请刷新后重试");
            }
            activities.forEach(store::insertActivity);
            events.forEach(factory -> publish(factory.apply(saved)));
            return saved;
        }
    }
}
