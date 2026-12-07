# chaos-process

## 职责

> 用法、规则与示例见 [状态机、流程引擎与 Saga](../capabilities/process-engine.md)。

| 包 | 内容 |
| --- | --- |
| `com.chaos.process.statemachine` | `StateMachineEngine`、`StateMachineDefinition`、Guard、Action |
| `com.chaos.process` | 流程模型（`ProcessDefinition`、`ProcessNode`、`ProcessTransition`、`MultiInstance`、`ProcessCondition`）、`ProcessEngine` 与实现 `DefaultProcessEngine`、存储端口 `ProcessStore`、`ProcessServiceTask`、错误码 `ProcessErrorCode` |
| `com.chaos.process.event` | 流程事件与 `ProcessEventListener` |
| `com.chaos.process.support` | `InMemoryProcessStore`（仅开发和测试） |
| `com.chaos.process.jdbc` | `JdbcProcessStore`、`JdbcSagaStateRepository` |
| `com.chaos.process.saga` | `SagaCoordinator`、`SagaDefinition`、`SagaStateRepository` |

流转规则全部在 `DefaultProcessEngine`，存储只负责读写；新增存储实现 `ProcessStore` 即可。
本模块只依赖 `chaos-core`（`spring-jdbc`、`jackson-databind`、`jackson-datatype-jsr310` 为 optional）。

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
    enabled: true
    engine: memory            # memory（仅开发）| jdbc | none
    table-prefix: chaos_process_
    overdue:
      enabled: true
      interval: 1m
      batch-size: 200
    saga:
      store: none             # none | jdbc
```

自动装配注册：`StateMachineEngine`、`SagaCoordinator`、按 `engine` 选择的 `ProcessStore`、`DefaultProcessEngine`
（汇总 `ProcessEventListener` 与 `ProcessServiceTask` Bean，并把事件转发为 Spring 事件）、启动时注册全部 `ProcessDefinition` Bean、
超时扫描任务；`saga.store=jdbc` 时注册 Saga 状态存储与恢复任务。

## 注意事项

- 建表脚本：`db/chaos-process-schema-{h2,mysql,postgresql}.sql`（流程与 Saga 的表），引擎不自动建表。
- `engine=jdbc` 需要容器中有 `JdbcOperations` 与 `PlatformTransactionManager`，缺少时不注册引擎。
- 生产模式使用 `InMemoryProcessStore` 会在启动时被生产安全检查拒绝。
- 应用自己提供 `ProcessEngine` Bean 时自动装配回退。
