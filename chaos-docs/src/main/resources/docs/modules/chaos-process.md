# chaos-process

## 职责

> 用法、规则与示例见 [状态机、流程引擎与 Saga](../capabilities/process-engine.md)。

| 包 | 内容 |
| --- | --- |
| `com.chaos.process.statemachine` | `StateMachineEngine`、`StateMachineDefinition`、Guard、Action |
| `com.chaos.process` | 流程模型（`ProcessDefinition`、`ProcessNode`、`ProcessTransition`、`MultiInstance`、`ProcessCondition`、`ProcessTimeoutPolicy`、`ProcessTimeoutAction`）、`ProcessEngine` 与实现 `DefaultProcessEngine`、存储端口 `ProcessStore`、`ProcessServiceTask`、错误码 `ProcessErrorCode` |
| `com.chaos.process.event` | 流程事件与 `ProcessEventListener` |
| `com.chaos.process.support` | `InMemoryProcessStore`（仅开发和测试） |
| `com.chaos.process.jdbc` | `JdbcProcessStore`、`JdbcSagaStateRepository` |
| `com.chaos.process.saga` | `SagaCoordinator`、`SagaDefinition`、`SagaStateRepository`、`SagaInstance` |
| `com.chaos.process.actuate` | `ProcessOpsEndpoint`（可选 Actuator 端点 `/actuator/chaosProcessOps`） |

流转规则全部在 `DefaultProcessEngine`，存储只负责读写；新增存储实现 `ProcessStore` 即可。
本模块只依赖 `chaos-core`（`spring-jdbc`、Jackson 3 `jackson-databind` 为 optional；Jackson 3 已内置 Java 时间类型支持）。

## 依赖方式

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-process-starter</artifactId>
</dependency>
```

只使用模型与接口的模块可以直接依赖 `com.chaos:chaos-process`。

## 配置

由 `ChaosProcessAutoConfiguration`（`chaos.process.*`）装配：

```yaml
chaos:
  process:
    engine: memory            # memory（仅开发）| jdbc | none
    table-prefix: chaos_process_
    overdue:
      enabled: true
      interval: 1m
      batch-size: 200
    saga:
      store: none             # none（仅内存，崩溃不补偿）| jdbc（持久化至 chaos_saga_instance 并启用崩溃恢复）
      recovery-enabled: true
      recovery-interval: 30s
      stale-after: 5m         # 必须大于单步最长执行耗时
      max-attempts: 5
    ops-endpoint:
      enabled: false          # 按需在内部管理端口 9090 开启 /actuator/chaosProcessOps
      min-retention: 1d       # 清理操作允许的最短保留期，低于它返回 400
```

自动装配注册：`StateMachineEngine`、`SagaCoordinator`、按 `engine` 选择的 `ProcessStore`、`DefaultProcessEngine`
（汇总 `ProcessEventListener` 与 `ProcessServiceTask` Bean，并把事件转发为 Spring 事件）、启动时注册全部 `ProcessDefinition` Bean、
超时扫描任务（自动还原任务所属 `tenantId` 上下文并按节点 `ProcessTimeoutPolicy` 执行仅告警、自动取消、自动通过或自动转交）；`saga.store=jdbc` 时注册 `JdbcSagaStateRepository` 与定时崩溃恢复任务（持久化并还原多租户上下文，跳过缺失定义的孤儿记录防止队头阻塞）；`ops-endpoint.enabled=true` 时注册 `/actuator/chaosProcessOps`（支持分页查询 `COMPENSATION_FAILED` Saga、触发 `retry` 补偿重试或 `resolve` 人工结单、以及 `DELETE` 归档过期终态 Saga 与已完结流程）。

## 注意事项

- 建表脚本：`db/chaos-process-schema-{h2,mysql,postgresql}.sql`（流程与 Saga 的表），引擎不自动建表。
- `engine=jdbc` 需要容器中有 `JdbcOperations` 与 `PlatformTransactionManager`，缺少时不注册引擎。
- 生产模式使用 `InMemoryProcessStore` 会在启动时被生产安全检查拒绝。
- 应用自己提供 `ProcessEngine` Bean 时自动装配回退。
