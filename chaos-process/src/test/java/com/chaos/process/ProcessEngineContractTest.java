package com.chaos.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.ErrorCodeConventions;
import com.chaos.core.result.PageQuery;
import com.chaos.process.event.ProcessCancelledEvent;
import com.chaos.process.event.ProcessCompletedEvent;
import com.chaos.process.event.ProcessEvent;
import com.chaos.process.event.ProcessTaskAssignedEvent;
import com.chaos.process.event.ProcessTaskCreatedEvent;
import com.chaos.process.event.ProcessTaskOverdueEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 流程引擎行为契约，内存与 JDBC 存储各运行一遍。
 *
 * @author Michael
 * @since 1.0.0
 */
abstract class ProcessEngineContractTest {

    private static final String TENANT = "tenant-a";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-05T08:00:00Z"));

    private final List<ProcessEvent> events = new ArrayList<>();

    private final AtomicBoolean failListener = new AtomicBoolean();

    private ProcessEngine engine;

    /**
     * 返回被测存储，每个测试一个全新实例。
     *
     * @return 存储
     */
    protected abstract ProcessStore newStore();

    @BeforeEach
    void setUp() {
        engine = new DefaultProcessEngine(newStore(), clock, null, List.of(event -> {
            if (failListener.get()) {
                throw new IllegalStateException("listener failed");
            }
            events.add(event);
        }), List.of(new ProcessServiceTask() {
            @Override
            public String name() {
                return "riskScore";
            }

            @Override
            public void execute(ProcessInstance instance, Map<String, Object> variables) {
                variables.put("risk", ((Number) variables.get("amount")).intValue() > 50_000 ? "HIGH" : "LOW");
            }
        }));
        engine.register(linearApproval());
        engine.register(conditionalApproval());
        engine.register(countersign(MultiInstance.all("approvers", "approve", "reject"), "countersign-all"));
        engine.register(countersign(MultiInstance.any("approvers", "approve", "reject"), "countersign-any"));
        engine.register(countersign(MultiInstance.ratio("approvers", 0.6, "approve", "reject"), "countersign-ratio"));
    }

    /**
     * 并发请求抢先占用同一请求号时，后写入的一方按业务冲突（409）返回，而不是底层唯一键异常。
     */
    @Test
    void insertRequestShouldReportConflictForDuplicateRequestId() {
        ProcessStore localStore = newStore();
        localStore.insertRequest(new ProcessStore.ProcessRequest("t1", "req-1", "COMPLETE", "task-a", "f1"));

        assertThatThrownBy(() -> localStore.insertRequest(
                new ProcessStore.ProcessRequest("t1", "req-1", "COMPLETE", "task-b", "f2")))
                .isInstanceOfSatisfying(ProcessException.class, ex -> assertThat(ex.errorCode())
                        .isEqualTo(ProcessErrorCode.PROCESS_REQUEST_CONFLICT));
        assertThat(localStore.findRequest("t1", "req-1")).get()
                .extracting(ProcessStore.ProcessRequest::entityId).isEqualTo("task-a");
    }

    /**
     * 未配置候选人的单人任务谁都不能领取，流程会卡住：注册时直接拒绝。
     */
    @Test
    void taskWithoutCandidatesShouldBeRejectedAtRegistration() {
        assertThatThrownBy(() -> engine.register(new ProcessDefinition("open-task", 1,
                List.of(ProcessNode.start("start"), ProcessNode.userTask("review", Set.of(), Set.of()),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "review"),
                        new ProcessTransition("review", "approve", "done")))))
                .isInstanceOf(com.chaos.core.diagnostic.ChaosDiagnosticException.class)
                .hasMessageContaining("review");
    }

    @Test
    void linearApprovalShouldFlowThroughTodoClaimCompleteAndPublishCompletion() {
        ProcessInstance instance = start("leave", "L-1", Map.of(), "alice");

        List<ProcessTask> todo = engine.todoTasks(new ProcessTaskQuery(TENANT, "bob", Set.of("manager"),
                new PageQuery(1, 10))).records();
        assertThat(todo).singleElement().satisfies(task -> assertThat(task.nodeKey()).isEqualTo("managerApprove"));
        assertThat(engine.todoTasks(new ProcessTaskQuery(TENANT, "carol", Set.of("staff"), null)).records()).isEmpty();

        ProcessTask claimed = engine.claim(new ProcessTaskClaimCommand(TENANT, todo.get(0).id(), "bob",
                Set.of("manager"), todo.get(0).version()));
        complete(claimed, "bob", "approve", Map.of());

        ProcessInstance finished = engine.instance(TENANT, instance.id());
        assertThat(finished.status()).isEqualTo(ProcessInstanceStatus.COMPLETED);
        assertThat(finished.endNodeKey()).isEqualTo("approved");
        assertThat(events).filteredOn(ProcessCompletedEvent.class::isInstance).singleElement()
                .satisfies(event -> assertThat(event.instance().endNodeKey()).isEqualTo("approved"));
        assertThat(engine.doneTasks(TENANT, "bob", null).records()).hasSize(1);
        assertThat(engine.startedInstances(TENANT, "alice", null).records()).extracting(ProcessInstance::id)
                .containsExactly(instance.id());
        assertThat(engine.history(TENANT, instance.id())).extracting(ProcessActivity::type).containsExactly(
                ProcessActivity.Type.STARTED, ProcessActivity.Type.CLAIMED, ProcessActivity.Type.COMPLETED,
                ProcessActivity.Type.ENDED);
    }

    @Test
    void startShouldBeIdempotentAndRejectSecondActiveInstance() {
        ProcessInstanceCommand command = new ProcessInstanceCommand(TENANT, "leave", "LEAVE", "L-2", null, Map.of(),
                "req-1", "alice");
        ProcessInstance first = engine.start(command);

        assertThat(engine.start(command).id()).isEqualTo(first.id());
        assertRejected(() -> engine.start(new ProcessInstanceCommand(TENANT, "leave", "LEAVE", "L-2", null, Map.of(),
                "req-2", "alice")), ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, 409);
        assertRejected(() -> engine.start(new ProcessInstanceCommand(TENANT, "leave", "LEAVE", "L-3", null, Map.of(),
                "req-1", "alice")), ProcessErrorCode.PROCESS_REQUEST_CONFLICT, 409);

        engine.withdraw(new ProcessInstanceOperation(TENANT, first.id(), "alice", "填错了"));
        assertThat(engine.start(new ProcessInstanceCommand(TENANT, "leave", "LEAVE", "L-2", null, Map.of(), "req-3",
                "alice")).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
    }

    @Test
    void gatewayAndServiceTaskShouldRouteByVariables() {
        ProcessInstance small = start("expense", "E-1", Map.of("amount", 800), "alice");
        assertThat(small.status()).isEqualTo(ProcessInstanceStatus.COMPLETED);
        assertThat(small.endNodeKey()).isEqualTo("autoApproved");
        assertThat(small.variables()).containsEntry("risk", "LOW");

        ProcessInstance large = start("expense", "E-2", Map.of("amount", 80_000), "alice");
        assertThat(large.status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(large.variables()).containsEntry("risk", "HIGH");
        assertThat(engine.activeTasks(TENANT, large.id())).extracting(ProcessTask::nodeKey).containsExactly("cfoApprove");
        assertThat(engine.history(TENANT, large.id())).filteredOn(a -> a.type() == ProcessActivity.Type.BRANCH_SELECTED)
                .extracting(ProcessActivity::event).containsExactly("high");
    }

    @Test
    void countersignAllShouldWaitForEveryoneAndRejectOnFirstRejection() {
        ProcessInstance passing = start("countersign-all", "C-1", Map.of("approvers", List.of("u1", "u2")), "alice");
        List<ProcessTask> tasks = engine.activeTasks(TENANT, passing.id());
        assertThat(tasks).extracting(ProcessTask::assigneeId).containsExactlyInAnyOrder("u1", "u2");

        complete(taskOf(tasks, "u1"), "u1", "approve", Map.of());
        assertThat(engine.instance(TENANT, passing.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        complete(taskOf(engine.activeTasks(TENANT, passing.id()), "u2"), "u2", "approve", Map.of());
        assertThat(engine.instance(TENANT, passing.id()).endNodeKey()).isEqualTo("approved");

        ProcessInstance rejecting = start("countersign-all", "C-2", Map.of("approvers", List.of("u1", "u2", "u3")), "alice");
        complete(taskOf(engine.activeTasks(TENANT, rejecting.id()), "u2"), "u2", "reject", Map.of());
        assertThat(engine.instance(TENANT, rejecting.id()).endNodeKey()).isEqualTo("rejected");
        assertThat(engine.activeTasks(TENANT, rejecting.id())).isEmpty();
    }

    @Test
    void countersignAnyAndRatioShouldDecideByRule() {
        ProcessInstance any = start("countersign-any", "C-3", Map.of("approvers", List.of("u1", "u2")), "alice");
        complete(taskOf(engine.activeTasks(TENANT, any.id()), "u2"), "u2", "approve", Map.of());
        assertThat(engine.instance(TENANT, any.id()).endNodeKey()).isEqualTo("approved");

        ProcessInstance ratio = start("countersign-ratio", "C-4", Map.of("approvers", List.of("u1", "u2", "u3")), "alice");
        complete(taskOf(engine.activeTasks(TENANT, ratio.id()), "u1"), "u1", "approve", Map.of());
        complete(taskOf(engine.activeTasks(TENANT, ratio.id()), "u2"), "u2", "reject", Map.of());
        assertThat(engine.instance(TENANT, ratio.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        complete(taskOf(engine.activeTasks(TENANT, ratio.id()), "u3"), "u3", "approve", Map.of());
        assertThat(engine.instance(TENANT, ratio.id()).endNodeKey()).isEqualTo("approved");
    }

    @Test
    void countersignWithoutApproversShouldBeRejected() {
        assertRejected(() -> start("countersign-all", "C-5", Map.of(), "alice"),
                ProcessErrorCode.PROCESS_ASSIGNEE_MISSING, 400);
    }

    @Test
    void transferAndDelegateShouldReassignTask() {
        ProcessInstance instance = start("leave", "L-4", Map.of(), "alice");
        ProcessTask task = claimFirst(instance, "bob");

        ProcessTask transferred = engine.transfer(new ProcessTaskTransferCommand(TENANT, task.id(), "bob", "dave",
                "出差", task.version()));
        assertThat(transferred.assigneeId()).isEqualTo("dave");
        assertRejected(() -> complete(transferred, "bob", "approve", Map.of()), ProcessErrorCode.PROCESS_TASK_FORBIDDEN, 403);

        ProcessTask delegated = engine.delegate(new ProcessTaskTransferCommand(TENANT, task.id(), "dave", "erin",
                "请核对金额", transferred.version()));
        assertThat(delegated.ownerId()).isEqualTo("dave");
        ProcessTask returned = complete(delegated, "erin", "approve", Map.of());
        assertThat(returned.assigneeId()).isEqualTo("dave");
        assertThat(returned.status()).isEqualTo(ProcessTaskStatus.CLAIMED);
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);

        complete(returned, "dave", "approve", Map.of());
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.COMPLETED);
        assertThat(events).filteredOn(ProcessTaskAssignedEvent.class::isInstance).hasSize(3);
        assertThat(engine.history(TENANT, instance.id())).extracting(ProcessActivity::type).contains(
                ProcessActivity.Type.TRANSFERRED, ProcessActivity.Type.DELEGATED, ProcessActivity.Type.RESOLVED);
    }

    @Test
    void withdrawCancelSuspendAndResumeShouldControlInstance() {
        ProcessInstance instance = start("leave", "L-5", Map.of(), "alice");
        assertRejected(() -> engine.withdraw(new ProcessInstanceOperation(TENANT, instance.id(), "bob", null)),
                ProcessErrorCode.PROCESS_INSTANCE_FORBIDDEN, 403);

        engine.suspend(new ProcessInstanceOperation(TENANT, instance.id(), "admin", "核查中"));
        ProcessTask task = engine.activeTasks(TENANT, instance.id()).get(0);
        assertRejected(() -> engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), "bob", Set.of("manager"),
                task.version())), ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, 409);
        engine.resume(new ProcessInstanceOperation(TENANT, instance.id(), "admin", null));

        ProcessInstance withdrawn = engine.withdraw(new ProcessInstanceOperation(TENANT, instance.id(), "alice", "不请了"));
        assertThat(withdrawn.status()).isEqualTo(ProcessInstanceStatus.CANCELLED);
        assertThat(withdrawn.endReason()).isEqualTo("不请了");
        assertThat(engine.activeTasks(TENANT, instance.id())).isEmpty();
        assertThat(events).filteredOn(ProcessCancelledEvent.class::isInstance).singleElement()
                .satisfies(event -> assertThat(((ProcessCancelledEvent) event).withdrawn()).isTrue());
        assertRejected(() -> engine.cancel(new ProcessInstanceOperation(TENANT, instance.id(), "admin", null)),
                ProcessErrorCode.PROCESS_INSTANCE_CONFLICT, 409);
    }

    @Test
    void overdueTasksShouldBeMarkedOnce() {
        ProcessInstance instance = start("leave", "L-6", Map.of(), "alice");

        assertThat(engine.markOverdueTasks(clock.instant().plus(Duration.ofHours(1)), 10)).isZero();
        assertThat(engine.markOverdueTasks(clock.instant().plus(Duration.ofHours(25)), 10)).isEqualTo(1);
        assertThat(engine.markOverdueTasks(clock.instant().plus(Duration.ofHours(26)), 10)).isZero();

        assertThat(engine.activeTasks(TENANT, instance.id()).get(0).overdue()).isTrue();
        assertThat(events).filteredOn(ProcessTaskOverdueEvent.class::isInstance).hasSize(1);
    }

    @Test
    void listenerFailureShouldRollBackTheOperation() {
        ProcessInstance instance = start("leave", "L-7", Map.of(), "alice");
        ProcessTask task = claimFirst(instance, "bob");
        failListener.set(true);

        assertThatThrownBy(() -> complete(task, "bob", "approve", Map.of())).hasMessageContaining("listener failed");

        failListener.set(false);
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(engine.activeTasks(TENANT, instance.id())).singleElement()
                .satisfies(active -> assertThat(active.status()).isEqualTo(ProcessTaskStatus.CLAIMED));
        complete(engine.activeTasks(TENANT, instance.id()).get(0), "bob", "approve", Map.of());
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.COMPLETED);
    }

    @Test
    void claimShouldEnforceCandidatesLeaseVersionAndTenant() {
        ProcessInstance instance = start("leave", "L-8", Map.of(), "alice");
        ProcessTask task = engine.activeTasks(TENANT, instance.id()).get(0);

        assertRejected(() -> engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), "carol", Set.of("staff"),
                task.version())), ProcessErrorCode.PROCESS_TASK_FORBIDDEN, 403);
        assertRejected(() -> engine.claim(new ProcessTaskClaimCommand("tenant-b", task.id(), "bob", Set.of("manager"),
                task.version())), ProcessErrorCode.PROCESS_TASK_NOT_FOUND, 404);
        ProcessTask claimed = engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), "bob", Set.of("manager"),
                task.version()));
        assertRejected(() -> engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), "frank", Set.of("manager"),
                claimed.version())), ProcessErrorCode.PROCESS_TASK_CONFLICT, 409);

        clock.advance(Duration.ofMinutes(31));
        ProcessTask reclaimed = engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), "frank",
                Set.of("manager"), claimed.version()));
        assertThat(reclaimed.assigneeId()).isEqualTo("frank");
        assertRejected(() -> complete(claimed, "bob", "approve", Map.of()), ProcessErrorCode.PROCESS_TASK_CONFLICT, 409);
    }

    /**
     * 存储按 ID 读取时不带租户条件，由引擎核对：知道其它租户的实例或任务 ID 也不能读取或操作，且与“不存在”无法区分。
     */
    @Test
    void operationsByIdShouldNotCrossTenants() {
        ProcessInstance instance = start("leave", "L-tenant", Map.of(), "alice");
        ProcessTask task = claimFirst(instance, "bob");
        String other = "tenant-b";
        ProcessInstanceOperation operation = new ProcessInstanceOperation(other, instance.id(), "alice", null);
        ProcessTaskTransferCommand transfer = new ProcessTaskTransferCommand(other, task.id(), "bob", "frank", null,
                task.version());

        List<Runnable> byInstance = List.of(
                () -> engine.instance(other, instance.id()),
                () -> engine.activeTasks(other, instance.id()),
                () -> engine.history(other, instance.id()),
                () -> engine.withdraw(operation), () -> engine.cancel(operation),
                () -> engine.suspend(operation), () -> engine.resume(operation));
        byInstance.forEach(action -> assertRejected(action, ProcessErrorCode.PROCESS_INSTANCE_NOT_FOUND, 404));
        List<Runnable> byTask = List.of(
                () -> engine.claim(new ProcessTaskClaimCommand(other, task.id(), "bob", Set.of("manager"),
                        task.version())),
                () -> engine.complete(new ProcessTaskCompletionCommand(other, task.id(), "approve", "bob", null,
                        task.version(), "cross-tenant", Map.of())),
                () -> engine.transfer(transfer), () -> engine.delegate(transfer));
        byTask.forEach(action -> assertRejected(action, ProcessErrorCode.PROCESS_TASK_NOT_FOUND, 404));

        assertThat(engine.todoTasks(new ProcessTaskQuery(other, "bob", Set.of("manager"), null)).records()).isEmpty();
        assertThat(engine.startedInstances(other, "alice", null).records()).isEmpty();
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        complete(task, "bob", "approve", Map.of());
        assertThat(engine.doneTasks(other, "bob", null).records()).isEmpty();
    }

    @Test
    void completionShouldBeIdempotentAndValidateEvent() {
        ProcessInstance instance = start("leave", "L-9", Map.of(), "alice");
        ProcessTask task = claimFirst(instance, "bob");

        assertRejected(() -> complete(task, "bob", "escalate", Map.of()), ProcessErrorCode.PROCESS_EVENT_INVALID, 400);
        ProcessTaskCompletionCommand command = new ProcessTaskCompletionCommand(TENANT, task.id(), "approve", "bob",
                "同意", task.version(), "done-1", Map.of("note", "ok"));
        ProcessTask first = engine.complete(command);
        assertThat(engine.complete(command).id()).isEqualTo(first.id());
        assertThat(events).filteredOn(ProcessTaskCreatedEvent.class::isInstance).hasSize(1);
    }

    @Test
    void registrationShouldBeIdempotentAndRejectChangedContent() {
        engine.register(linearApproval());

        ProcessDefinition changed = new ProcessDefinition("leave", 1,
                List.of(ProcessNode.start("start"), ProcessNode.end("approved")),
                List.of(new ProcessTransition("start", "START", "approved")));
        assertRejected(() -> engine.register(changed), ProcessErrorCode.PROCESS_DEFINITION_CONFLICT, 409);
        assertThatThrownBy(() -> engine.register(new ProcessDefinition("auto", 1,
                List.of(ProcessNode.start("start"), ProcessNode.serviceTask("calc", "missing"), ProcessNode.end("end")),
                List.of(new ProcessTransition("start", "START", "calc"), new ProcessTransition("calc", "done", "end")))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing");
    }

    @Test
    void overdueScanShouldRestoreTenantContextApplyTimeoutPoliciesAndPurgeCompletedRecords() {
        List<String> observedOverdueTenants = new ArrayList<>();
        ProcessStore localStore = newStore();
        DefaultProcessEngine localEngine = new DefaultProcessEngine(localStore, clock, null, List.of(event -> {
            if (event instanceof ProcessTaskOverdueEvent) {
                observedOverdueTenants.add(RequestContext.tenantId());
            }
        }), List.of());

        localEngine.register(new ProcessDefinition("auto-cancel-flow", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoCancel("SLA 超时取消")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));

        localEngine.register(new ProcessDefinition("auto-complete-flow", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoComplete("ok", "超时自动通过")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));

        localEngine.register(new ProcessDefinition("auto-transfer-flow", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoTransfer("director", "超时升级主管")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));

        ProcessInstance cancelInst = localEngine.start(new ProcessInstanceCommand(
                TENANT, "auto-cancel-flow", "DOC", "AC-1", null, Map.of(), "req-ac-1", "alice"));
        ProcessInstance completeInst = localEngine.start(new ProcessInstanceCommand(
                "tenant-b", "auto-complete-flow", "DOC", "AP-1", null, Map.of(), "req-ap-1", "alice"));
        ProcessInstance transferInst = localEngine.start(new ProcessInstanceCommand(
                TENANT, "auto-transfer-flow", "DOC", "AT-1", null, Map.of(), "req-at-1", "alice"));

        RequestContext.clear();
        clock.advance(Duration.ofHours(2));
        int marked = localEngine.markOverdueTasks(clock.instant(), 10);
        assertThat(marked).isEqualTo(3);
        assertThat(RequestContext.current()).isEmpty();
        assertThat(observedOverdueTenants).containsExactlyInAnyOrder(TENANT, "tenant-b", TENANT);

        assertThat(localEngine.instance(TENANT, cancelInst.id()).status()).isEqualTo(ProcessInstanceStatus.CANCELLED);
        assertThat(localEngine.instance("tenant-b", completeInst.id()).status())
                .isEqualTo(ProcessInstanceStatus.COMPLETED);
        List<ProcessTask> transferredTasks = localEngine.activeTasks(TENANT, transferInst.id());
        assertThat(transferredTasks).singleElement()
                .satisfies(t -> assertThat(t.assigneeId()).isEqualTo("director"));

        int purged = localEngine.purgeCompletedBefore(clock.instant().plusSeconds(60), 10);
        assertThat(purged).isEqualTo(2);
        assertThat(localStore.findInstance(cancelInst.id())).isEmpty();
        assertThat(localStore.findInstance(completeInst.id())).isEmpty();
        assertThat(localStore.findRequest(TENANT, "req-ac-1")).isEmpty();
        assertThat(localStore.findRequest("tenant-b", "req-ap-1")).isEmpty();
        assertThat(localStore.findInstance(transferInst.id())).isPresent();
    }

    @Test
    void overdueScanShouldMarkTaskAndContinueWhenTimeoutPolicyFails() {
        ProcessStore localStore = newStore();
        ProcessServiceTask failing = new ProcessServiceTask() {
            @Override
            public String name() {
                return "explode";
            }

            @Override
            public void execute(ProcessInstance instance, Map<String, Object> variables) {
                throw new IllegalStateException("downstream unavailable");
            }
        };
        DefaultProcessEngine localEngine = new DefaultProcessEngine(localStore, clock, null, List.of(), List.of(failing));
        localEngine.register(new ProcessDefinition("broken-auto-complete", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoComplete("ok", "超时自动通过")),
                        ProcessNode.serviceTask("calc", "explode"),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "calc"),
                        new ProcessTransition("calc", "done", "done"))));
        localEngine.register(new ProcessDefinition("notify-only", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of()).withDueIn(Duration.ofHours(2)),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));
        ProcessInstance broken = localEngine.start(new ProcessInstanceCommand(
                TENANT, "broken-auto-complete", "DOC", "B-1", null, Map.of(), "req-b-1", "alice"));
        ProcessInstance healthy = localEngine.start(new ProcessInstanceCommand(
                TENANT, "notify-only", "DOC", "H-1", null, Map.of(), "req-h-1", "alice"));

        clock.advance(Duration.ofHours(3));

        assertThat(localEngine.markOverdueTasks(clock.instant(), 10)).isEqualTo(2);
        assertThat(localEngine.activeTasks(TENANT, broken.id())).singleElement()
                .satisfies(task -> assertThat(task.overdue()).isTrue());
        assertThat(localEngine.instance(TENANT, broken.id()).status()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(localEngine.activeTasks(TENANT, healthy.id())).singleElement()
                .satisfies(task -> assertThat(task.overdue()).isTrue());
        assertThat(localEngine.markOverdueTasks(clock.instant(), 10)).isZero();
    }

    @Test
    void resumeShouldApplyTimeoutPolicyOfTaskThatBecameOverdueWhileSuspended() {
        engine.register(new ProcessDefinition("suspended-auto-cancel", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoCancel("SLA 超时取消")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));
        ProcessInstance instance = start("suspended-auto-cancel", "SC-1", Map.of(), "alice");
        engine.suspend(new ProcessInstanceOperation(TENANT, instance.id(), "admin", "核查中"));

        clock.advance(Duration.ofHours(2));
        assertThat(engine.markOverdueTasks(clock.instant(), 10)).isEqualTo(1);
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.SUSPENDED);
        assertThat(engine.activeTasks(TENANT, instance.id())).singleElement()
                .satisfies(task -> assertThat(task.overdue()).isTrue());

        ProcessInstance resumed = engine.resume(new ProcessInstanceOperation(TENANT, instance.id(), "admin", null));

        assertThat(resumed.status()).isEqualTo(ProcessInstanceStatus.CANCELLED);
        assertThat(engine.instance(TENANT, instance.id()).status()).isEqualTo(ProcessInstanceStatus.CANCELLED);
        assertThat(engine.activeTasks(TENANT, instance.id())).isEmpty();
    }

    @Test
    void autoTransferShouldRestartTimerSoNewAssigneeCanTimeOutAgain() {
        engine.register(new ProcessDefinition("transfer-twice", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoTransfer("director", "超时升级主管")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));
        ProcessInstance instance = start("transfer-twice", "TT-1", Map.of(), "alice");

        clock.advance(Duration.ofHours(2));
        assertThat(engine.markOverdueTasks(clock.instant(), 10)).isEqualTo(1);
        Instant transferredAt = clock.instant();
        assertThat(engine.activeTasks(TENANT, instance.id())).singleElement().satisfies(task -> {
            assertThat(task.assigneeId()).isEqualTo("director");
            assertThat(task.overdue()).isFalse();
            assertThat(task.dueAt()).isEqualTo(transferredAt.plus(Duration.ofHours(1)));
        });

        assertThat(engine.markOverdueTasks(clock.instant().plus(Duration.ofMinutes(30)), 10)).isZero();
        assertThat(engine.markOverdueTasks(clock.instant().plus(Duration.ofHours(2)), 10)).isEqualTo(1);
        assertThat(events).filteredOn(ProcessTaskOverdueEvent.class::isInstance).hasSize(2);
    }

    @Test
    void completionShouldOnlyWriteWhitelistedVariables() {
        engine.register(reviewThenRouteByAmount(Set.of("note")));
        ProcessInstance instance = start("guarded-expense", "G-1", Map.of("amount", 80_000), "alice");
        ProcessTask task = claimFirst(instance, "bob");

        assertRejected(() -> complete(task, "bob", "submit", Map.of("note", "ok", "amount", 1)),
                ProcessErrorCode.PROCESS_VARIABLE_NOT_WRITABLE, 400);
        assertThat(engine.instance(TENANT, instance.id()).variables()).containsEntry("amount", 80_000)
                .doesNotContainKey("note");
        assertThat(engine.activeTasks(TENANT, instance.id())).singleElement()
                .satisfies(active -> assertThat(active.status()).isEqualTo(ProcessTaskStatus.CLAIMED));

        complete(task, "bob", "submit", Map.of("note", "ok"));
        ProcessInstance routed = engine.instance(TENANT, instance.id());
        assertThat(routed.variables()).containsEntry("note", "ok").containsEntry("amount", 80_000);
        assertThat(engine.activeTasks(TENANT, instance.id())).extracting(ProcessTask::nodeKey)
                .containsExactly("cfoApprove");
    }

    @Test
    void emptyWhitelistShouldRejectAnyVariableWhileAllowingPlainCompletion() {
        engine.register(reviewThenRouteByAmount(Set.of()));
        ProcessInstance instance = start("guarded-expense", "G-2", Map.of("amount", 500), "alice");
        ProcessTask task = claimFirst(instance, "bob");

        assertRejected(() -> complete(task, "bob", "submit", Map.of("note", "ok")),
                ProcessErrorCode.PROCESS_VARIABLE_NOT_WRITABLE, 400);
        complete(task, "bob", "submit", Map.of());
        assertThat(engine.instance(TENANT, instance.id()).endNodeKey()).isEqualTo("approved");
    }

    @Test
    void nodeWithoutWhitelistShouldKeepAcceptingAnyVariableByDefault() {
        ProcessInstance instance = start("leave", "L-10", Map.of("days", 3), "alice");
        ProcessTask task = claimFirst(instance, "bob");

        complete(task, "bob", "approve", Map.of("days", 1, "note", "ok"));

        assertThat(engine.instance(TENANT, instance.id()).variables()).containsEntry("days", 1)
                .containsEntry("note", "ok");
    }

    @Test
    void strictModeShouldRejectWritesToUndeclaredNodesAndKeepTimeoutAutoCompletion() {
        DefaultProcessEngine strict = new DefaultProcessEngine(newStore(), clock, null, List.of(), List.of(), true);
        strict.register(linearApproval());
        strict.register(reviewThenRouteByAmount(Set.of("note")));
        strict.register(new ProcessDefinition("strict-auto-complete", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("step1", Set.of("bob"), Set.of())
                                .withDueIn(Duration.ofHours(1))
                                .withTimeoutPolicy(ProcessTimeoutPolicy.autoComplete("ok", "超时自动通过")),
                        ProcessNode.end("done")),
                List.of(new ProcessTransition("start", "START", "step1"),
                        new ProcessTransition("step1", "ok", "done"))));

        ProcessInstance leave = strict.start(new ProcessInstanceCommand(TENANT, "leave", "DOC", "S-1", null,
                Map.of(), "strict-start-1", "alice"));
        ProcessTask leaveTask = claim(strict, leave, "bob");
        assertRejected(() -> strict.complete(new ProcessTaskCompletionCommand(TENANT, leaveTask.id(), "approve", "bob",
                null, leaveTask.version(), "strict-done-1", Map.of("note", "ok"))),
                ProcessErrorCode.PROCESS_VARIABLE_NOT_WRITABLE, 400);
        strict.complete(new ProcessTaskCompletionCommand(TENANT, leaveTask.id(), "approve", "bob", null,
                leaveTask.version(), "strict-done-2"));
        assertThat(strict.instance(TENANT, leave.id()).endNodeKey()).isEqualTo("approved");

        ProcessInstance guarded = strict.start(new ProcessInstanceCommand(TENANT, "guarded-expense", "DOC", "S-2", null,
                Map.of("amount", 500), "strict-start-2", "alice"));
        ProcessTask guardedTask = claim(strict, guarded, "bob");
        strict.complete(new ProcessTaskCompletionCommand(TENANT, guardedTask.id(), "submit", "bob", null,
                guardedTask.version(), "strict-done-3", Map.of("note", "ok")));
        assertThat(strict.instance(TENANT, guarded.id()).variables()).containsEntry("note", "ok");

        ProcessInstance timed = strict.start(new ProcessInstanceCommand(TENANT, "strict-auto-complete", "DOC", "S-3",
                null, Map.of(), "strict-start-3", "alice"));
        claim(strict, timed, "bob");
        assertThat(strict.markOverdueTasks(clock.instant().plus(Duration.ofHours(2)), 10)).isEqualTo(1);
        assertThat(strict.instance(TENANT, timed.id()).endNodeKey()).isEqualTo("done");
    }

    @Test
    void registrationShouldTreatWritableVariablesAsDefinitionContent() {
        engine.register(reviewThenRouteByAmount(Set.of("note", "attachment")));
        engine.register(reviewThenRouteByAmount(Set.of("attachment", "note")));

        assertRejected(() -> engine.register(reviewThenRouteByAmount(Set.of("note", "amount"))),
                ProcessErrorCode.PROCESS_DEFINITION_CONFLICT, 409);
        assertRejected(() -> engine.register(reviewThenRouteByAmount(Set.of())),
                ProcessErrorCode.PROCESS_DEFINITION_CONFLICT, 409);
        assertRejected(() -> engine.register(reviewThenRouteByAmount(null)),
                ProcessErrorCode.PROCESS_DEFINITION_CONFLICT, 409);
    }

    private ProcessInstance start(String processCode, String businessId, Map<String, Object> variables, String operator) {
        return engine.start(new ProcessInstanceCommand(TENANT, processCode, "DOC", businessId, null, variables,
                UUID.randomUUID().toString(), operator));
    }

    private ProcessTask claimFirst(ProcessInstance instance, String operator) {
        ProcessTask task = engine.activeTasks(TENANT, instance.id()).get(0);
        return engine.claim(new ProcessTaskClaimCommand(TENANT, task.id(), operator, Set.of("manager"), task.version()));
    }

    private ProcessTask complete(ProcessTask task, String operator, String event, Map<String, Object> variables) {
        return engine.complete(new ProcessTaskCompletionCommand(TENANT, task.id(), event, operator, null,
                task.version(), UUID.randomUUID().toString(), variables));
    }

    private static ProcessTask claim(ProcessEngine target, ProcessInstance instance, String operator) {
        ProcessTask task = target.activeTasks(TENANT, instance.id()).get(0);
        return target.claim(new ProcessTaskClaimCommand(TENANT, task.id(), operator, Set.of("manager"), task.version()));
    }

    private static ProcessTask taskOf(List<ProcessTask> tasks, String assignee) {
        return tasks.stream().filter(task -> assignee.equals(task.assigneeId())).findFirst().orElseThrow();
    }

    private static void assertRejected(Runnable action, ProcessErrorCode errorCode, int httpStatus) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ProcessException.class, ex -> {
            assertThat(ex.errorCode()).isEqualTo(errorCode);
            assertThat(ErrorCodeConventions.httpStatus(ex.errorCode().code(), true)).isEqualTo(httpStatus);
        });
    }

    private static ProcessDefinition linearApproval() {
        return new ProcessDefinition("leave", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("managerApprove", Set.of(), Set.of("manager"))
                                .withClaimLease(Duration.ofMinutes(30)).withDueIn(Duration.ofHours(24)),
                        ProcessNode.end("approved"), ProcessNode.end("rejected")),
                List.of(new ProcessTransition("start", "START", "managerApprove"),
                        new ProcessTransition("managerApprove", "approve", "approved"),
                        new ProcessTransition("managerApprove", "reject", "rejected")));
    }

    private static ProcessDefinition conditionalApproval() {
        return new ProcessDefinition("expense", 1,
                List.of(ProcessNode.start("start"), ProcessNode.serviceTask("score", "riskScore"),
                        ProcessNode.gateway("byAmount"),
                        ProcessNode.userTask("cfoApprove", Set.of("cfo"), Set.of()),
                        ProcessNode.end("autoApproved"), ProcessNode.end("approved"), ProcessNode.end("rejected")),
                List.of(new ProcessTransition("start", "START", "score"),
                        new ProcessTransition("score", "scored", "byAmount"),
                        new ProcessTransition("byAmount", "high", "cfoApprove", "amount > 10000 && risk == 'HIGH'"),
                        new ProcessTransition("byAmount", "low", "autoApproved"),
                        new ProcessTransition("cfoApprove", "approve", "approved"),
                        new ProcessTransition("cfoApprove", "reject", "rejected")));
    }

    /**
     * 经办人复核后按金额分流：复核节点声明可写变量，金额由发起时确定，经办人不能改写。
     */
    private static ProcessDefinition reviewThenRouteByAmount(Set<String> writableVariables) {
        return new ProcessDefinition("guarded-expense", 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("review", Set.of("bob"), Set.of()).withWritableVariables(writableVariables),
                        ProcessNode.gateway("byAmount"),
                        ProcessNode.userTask("cfoApprove", Set.of("cfo"), Set.of()),
                        ProcessNode.end("approved"), ProcessNode.end("rejected")),
                List.of(new ProcessTransition("start", "START", "review"),
                        new ProcessTransition("review", "submit", "byAmount"),
                        new ProcessTransition("byAmount", "high", "cfoApprove", "amount > 10000"),
                        new ProcessTransition("byAmount", "low", "approved"),
                        new ProcessTransition("cfoApprove", "approve", "approved"),
                        new ProcessTransition("cfoApprove", "reject", "rejected")));
    }

    private static ProcessDefinition countersign(MultiInstance multiInstance, String code) {
        return new ProcessDefinition(code, 1,
                List.of(ProcessNode.start("start"),
                        ProcessNode.userTask("review", Set.of(), Set.of()).withMultiInstance(multiInstance),
                        ProcessNode.end("approved"), ProcessNode.end("rejected")),
                List.of(new ProcessTransition("start", "START", "review"),
                        new ProcessTransition("review", "approve", "approved"),
                        new ProcessTransition("review", "reject", "rejected")));
    }

    /**
     * 可手动推进的时钟。
     */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
