# 状态机、流程引擎与 Saga

`chaos-process` 提供三种能力，按场景选用：

| 能力 | 适用场景 | 状态保存在 |
| --- | --- | --- |
| 状态机 `StateMachineEngine` | 单据自身的状态流转（订单：待支付 → 已支付 → 已发货） | 业务单据的状态字段 |
| 流程引擎 `ProcessEngine` | 需要人参与的审批（请假、报销、大额发放），有待办、领取、会签、转办 | 流程表（内存或 JDBC） |
| Saga `SagaCoordinator` | 跨服务的多步操作，失败时逆序补偿 | 内存或 `chaos_saga_instance` |

流程引擎不直接修改业务单据：流程结束时发出事件，业务在监听器中按结果更新单据（见 [流程事件](#流程事件与业务回写)）。

## 接入

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-process-starter</artifactId>
</dependency>
```

```yaml
chaos:
  process:
    engine: jdbc            # memory（默认，仅开发）| jdbc | none
    table-prefix: chaos_process_
    overdue:
      interval: 1m          # 超时扫描间隔
```

`engine=jdbc` 需要应用已有 `DataSource` 与事务管理器，并按方言执行 `db/chaos-process-schema-{mysql,postgresql,h2}.sql`
（引擎不自动建表）。生产模式下使用内存存储会在启动时被生产安全检查拒绝。`engine=none` 时不注册引擎。

超时扫描和 Saga 恢复是框架后台任务：容器中存在 `DistributedLock`（引入 `chaos-redis-starter` 即有）时，每一轮只有拿到锁的实例执行，
其他实例跳过；没有分布式锁时每个实例都执行。两种情况下结果都正确（更新都带版本号条件），锁只是避免多实例重复扫描。

## 状态机

```java
StateMachineDefinition<OrderStatus, OrderEvent, PayContext> definition =
    StateMachineDefinition.<OrderStatus, OrderEvent, PayContext>builder()
        .transition(OrderStatus.CREATED, OrderEvent.PAY, OrderStatus.PAID,
            List.of(context -> context.amountMatches()),
            (source, event, target, context) -> context.recordPayment())
        .transition(OrderStatus.CREATED, OrderEvent.CANCEL, OrderStatus.CANCELED)
        .build();

StateMachineResult<OrderStatus, OrderEvent> result = stateMachineEngine.fire(definition, order.status(), event, context);
```

- 状态机无状态：加载单据、`fire`、按版本更新单据都由应用服务在同一事务中完成。
- 当前状态没有该事件的转换时抛出 `StateMachineException`，错误码 `STATE_TRANSITION_CONFLICT`（HTTP 409）；
  前置条件不满足为 `STATE_GUARD_REJECTED`（HTTP 400）。两者都是业务拒绝，不计入 5xx。
- 注入自动装配的 `StateMachineEngine` Bean（接入指标），不要自行 `new`。

## 流程定义

流程定义是不可变快照，按“租户 + 编码 + 版本”标识；租户为 `null` 是所有租户共享的定义，租户有专属定义时优先使用。
声明为 `ProcessDefinition` Bean 即在启动时自动注册：相同内容重复注册无副作用，内容变化必须提升版本号，否则启动失败。
运行中的实例固定使用发起时的版本。

```java
@Bean
ProcessDefinition expenseApproval() {
    return new ProcessDefinition("expense", 1,
        List.of(ProcessNode.start("start"),
                ProcessNode.serviceTask("score", "riskScore"),
                ProcessNode.gateway("byAmount"),
                ProcessNode.userTask("managerReview", Set.of(), Set.of("manager"))
                        .withClaimLease(Duration.ofHours(2)).withDueIn(Duration.ofHours(24)),
                ProcessNode.userTask("directorCountersign", Set.of(), Set.of())
                        .withMultiInstance(MultiInstance.all("directors", "approve", "reject")),
                ProcessNode.end("approved"), ProcessNode.end("rejected")),
        List.of(new ProcessTransition("start", "START", "score"),
                new ProcessTransition("score", "scored", "byAmount"),
                new ProcessTransition("byAmount", "large", "directorCountersign", "amount > 10000 || risk == 'HIGH'"),
                new ProcessTransition("byAmount", "normal", "managerReview"),
                new ProcessTransition("managerReview", "approve", "approved"),
                new ProcessTransition("managerReview", "reject", "rejected"),
                new ProcessTransition("directorCountersign", "approve", "approved"),
                new ProcessTransition("directorCountersign", "reject", "rejected")));
}
```

| 节点 | 行为 |
| --- | --- |
| `START` | 唯一，只有一条事件为 `START` 的出线 |
| `USER_TASK` | 单人任务：候选用户或角色领取后办理；可设领取租约 `withClaimLease`、办理时限 `withDueIn`。会签：见下文 |
| `SERVICE_TASK` | 到达时同步执行按名称注册的 `ProcessServiceTask` Bean，可读写流程变量，然后沿唯一出线继续 |
| `EXCLUSIVE_GATEWAY` | 按定义顺序对出线条件求值，第一条成立的生效；没有条件的出线是默认分支（至多一条）；都不成立且没有默认分支时操作失败（`PROCESS_BRANCH_UNMATCHED`） |
| `END` | 可以有多个；到达的结束节点记在实例的 `endNodeKey`，业务据此判断结果 |

定义在构造时校验：节点与连线完整、所有节点可达且能到达结束节点、只有网关出线能带条件且语法正确、服务任务只有一条出线、
会签节点的出线恰好是通过与驳回两个事件。服务任务引用的名称未注册时注册定义失败。

**条件语法**（`ProcessCondition`）：变量名（支持 `a.b` 访问嵌套 Map）、数字、单引号字符串、`true` / `false` / `null`，
运算符 `== != > >= < <=`、`&& || !` 与括号。数字按数值比较（`1 == 1.0`），不存在的变量为 `null`。不支持方法调用，
定义来自配置或数据库也不会执行任意代码。

### 会签

```java
ProcessNode.userTask("review", Set.of(), Set.of())
        .withMultiInstance(MultiInstance.all("directors", "approve", "reject"));
```

节点激活时为每个审批人各创建一条已指派的任务（不需要领取）。审批人取自流程变量（如发起时传入 `directors = [u1, u2]`），
变量为空时取节点的候选用户，都为空时操作失败（`PROCESS_ASSIGNEE_MISSING`）。

| 规则 | 工厂方法 | 结果 |
| --- | --- | --- |
| 会签 | `MultiInstance.all` | 全部通过才通过；任一驳回立即驳回 |
| 或签 | `MultiInstance.any` | 第一个办理人的操作即为结果 |
| 比例 | `MultiInstance.ratio(var, 0.6, ...)` | 通过人数达到比例即通过；剩余人数已无法达到比例即驳回 |

结果确定后，其余未办理的任务自动取消，节点沿结果事件的出线继续。

## 操作

| 方法 | 说明 |
| --- | --- |
| `start` | 发起；同一业务对象同一流程只能有一个未结束的实例（409），`requestId` 幂等 |
| `claim` | 候选人领取单人任务；租约过期后其他候选人可重新领取 |
| `complete` | 办理人办理并推进流程，可同时写入流程变量（供后续网关使用）；`requestId` 幂等 |
| `transfer` | 转办：任务交给他人办理，原办理人退出 |
| `delegate` | 委派：任务交给他人处理，对方“办理”后任务回到委派人，由委派人继续办理 |
| `withdraw` | 发起人撤回（非发起人 403） |
| `cancel` / `suspend` / `resume` | 管理操作，调用方负责权限校验；挂起期间任务不能领取、办理、转办 |
| `todoTasks` | 我的待办：指派给我的任务 + 我或我的角色可领取的任务（未配置候选人的任务不进入任何人的待办） |
| `doneTasks` / `startedInstances` | 我的已办 / 我发起的 |
| `activeTasks` / `history` | 实例的当前任务 / 流转历史（发起、领取、办理、转办、委派、网关分支、服务任务、超时、撤回、结束） |

所有方法显式传入租户，跨租户访问按“不存在”处理（404）。

**并发**：实例上的每次操作都按实例版本号条件更新，同一实例的并发操作只有一个成功，其余返回 409，刷新后重试。
任务操作还校验调用方传入的任务版本，防止基于过期页面操作。

**错误码**（`ProcessErrorCode`，均为业务拒绝）：`*_NOT_FOUND` 404、`*_FORBIDDEN` 403、`*_CONFLICT` 409，
`PROCESS_EVENT_INVALID`、`PROCESS_BRANCH_UNMATCHED`、`PROCESS_ASSIGNEE_MISSING` 400。

## 流程事件与业务回写

| 事件 | 时机 |
| --- | --- |
| `ProcessStartedEvent` | 发起 |
| `ProcessTaskCreatedEvent` | 产生新任务（可发待办提醒） |
| `ProcessTaskAssignedEvent` | 转办、委派、委派处理后回到委派人 |
| `ProcessTaskCompletedEvent` | 任务办理 |
| `ProcessTaskOverdueEvent` | 任务超过办理时限，每个任务只发一次；由业务决定提醒、升级还是转办 |
| `ProcessCompletedEvent` | 到达结束节点，`instance().endNodeKey()` 为结果 |
| `ProcessCancelledEvent` | 撤回或取消，`withdrawn()` 区分两者 |

事件在流程操作的事务内、状态写入之后同步发布，并转发为 Spring 事件；也可以实现 `ProcessEventListener` Bean。
**监听器抛出异常会让流程操作回滚**，因此在监听器中更新单据与流程推进是原子的：

```java
@EventListener
public void onCompleted(ProcessCompletedEvent event) {
    if (!"points-grant-approval".equals(event.instance().processCode())) {
        return;
    }
    PointsGrantRequestEntity request = pointsGrantRequestMapper.selectById(Long.valueOf(event.instance().businessId()));
    if ("approved".equals(event.instance().endNodeKey())) {
        pointsService.grantPoints(...);
    }
    ...
}
```

要获得这种原子性，调用 `start` / `complete` 的应用服务方法需要 `@Transactional`，且使用 JDBC 存储与业务同一个数据源。
耗时或调用外部系统的动作（发短信、调其他服务）放在 `@TransactionalEventListener(phase = AFTER_COMMIT)` 或发出集成事件，
不要在事务内同步执行。

完整示例见 `chaos-examples/example-crm` 的积分发放审批（`points` 包：`PointsApprovalProcess`、`PointsApprovalServiceImpl`、
`PointsApprovalListener`、`PointsApprovalController`）：金额超过 5000 走总监会签，否则经理审批，通过后写入积分流水。

## 持久化表

| 表 | 作用 |
| --- | --- |
| `chaos_process_definition` | 定义 JSON 快照，主键 `(tenant_id, process_code, definition_version)` |
| `chaos_process_instance` | 实例；唯一索引 `(tenant_id, process_code, business_type, business_id, running_marker)` 保证同一业务对象只有一个未结束实例 |
| `chaos_process_task` | 任务：状态、办理人、会签分组、租约、时限、版本 |
| `chaos_process_task_candidate` | 任务候选用户与角色，待办查询按它走索引 |
| `chaos_process_activity` | 流转历史 |
| `chaos_process_request` | 发起与办理的幂等记录 |
| `chaos_saga_instance` | Saga 实例进度（`chaos.process.saga.store=jdbc` 时使用） |

## 指标

| 指标 | outcome |
| --- | --- |
| `chaos.process.state.transitions` | `completed`、`invalid`、`guard-rejected`、`action-error` |
| `chaos.process.instances.started` | `started`、`replayed`、`conflict` |
| `chaos.process.tasks.claimed` | `claimed`、`conflict`、`forbidden` |
| `chaos.process.tasks.completed` | `completed`、`replayed`、`conflict` |

启动报告和 `/actuator/health` 的 `chaosRuntime` 组件显示所选存储，便于确认生产环境没有误用内存存储。

## Saga 编排与崩溃恢复

`SagaCoordinator` 按顺序执行步骤，任一步失败时按已完成步骤的逆序补偿。有两种用法：

| 用法 | 进度保存 | 进程在两步之间崩溃 |
| --- | --- | --- |
| `execute(name, steps, context)` | 只在内存 | 不补偿，需要对账兜底 |
| `execute(sagaDefinition, context)` + `chaos.process.saga.store=jdbc` | 每步成功后写 `chaos_saga_instance` | 恢复任务接管并补偿 |

可恢复的 Saga 声明为 `SagaDefinition` Bean。步骤必须无状态，执行需要和产生的数据都放在上下文里，上下文在每一步成功后编码保存：

```java
@Bean
SagaDefinition<CheckoutContext> checkoutSaga(InventoryFacade inventoryFacade, OrderRemotePort orderRemotePort,
        ObjectMapper objectMapper) {
    SagaStep<CheckoutContext> reserveStock = new SagaStep<>() {
        public String name() { return "reserve-stock"; }
        public void execute(CheckoutContext context) { inventoryFacade.reserve(context.orderNo(), context.skuCode()); }
        // 按业务单号释放：正向可能没有发生，必须幂等
        public void compensate(CheckoutContext context) { inventoryFacade.releaseByOrderNo(context.orderNo()); }
    };
    SagaStep<CheckoutContext> createOrder = ...;
    return new SagaDefinition<>("checkout", List.of(reserveStock, createOrder),
            context -> writeJson(objectMapper, context), data -> readJson(objectMapper, data, CheckoutContext.class));
}
```

```yaml
chaos:
  process:
    saga:
      store: jdbc            # none（默认）| jdbc
      stale-after: 5m        # 多久未更新视为执行进程已崩溃，必须大于单步最长耗时
      max-attempts: 5        # 补偿失败后的重试次数上限，超过后需人工处理
      recovery-interval: 30s
```

恢复规则：

- `RUNNING` 超过 `stale-after` 未更新：执行进程视为已崩溃。崩溃时正在执行的那一步可能已经生效，也会被补偿，因此**每一步的补偿都必须幂等，并能处理正向没有发生的情况**。
- `COMPENSATING` 超过 `stale-after` 未更新：继续补偿未完成的步骤。
- `COMPENSATION_FAILED`：按 `max-attempts` 重试失败的补偿；超过后记录 ERROR，需要人工处理。
- 多实例部署时恢复任务每轮只在拿到分布式锁的节点执行（没有 `DistributedLock` 时每个节点都执行），并以 `version` 乐观锁保证同一实例只被一个节点处理；执行进程发现实例已被接管时停止推进，结果的 `failure` 为 “taken over”。
- 实例对应的 `SagaDefinition` 未注册（改名或下线）时跳过并记录 WARN；Saga 名称和步骤名称一旦上线不要修改。
- 涉及资金的流程在补偿之外仍应有对账。

指标：`chaos.process.saga.executions`（outcome：`completed`、`compensated`、`compensation_failed`、`taken_over`）、
`chaos.process.saga.recoveries`（outcome：`compensated`、`compensation_failed`、`definition_missing`），标签 `saga` 为 Saga 名称。

## 边界

- 没有流程设计器、BPMN 导入、可视化监控与管理后台；定义用 Java 代码（或自行从数据库加载后注册）。
- 不支持并行网关、子流程、定时器节点、补签与加签；超时只发事件，不自动执行动作。
- 服务任务在流程操作的事务内同步执行，不适合远程调用；需要可靠的异步步骤用集成事件或 Saga。
- 复杂审批（动态加签、流程图回退到任意节点、可视化设计）需要时接入 Flowable 等成熟引擎，`ProcessEngine` 可以作为对它的适配接口。
