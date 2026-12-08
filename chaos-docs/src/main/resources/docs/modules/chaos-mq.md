# chaos-mq

## 职责

源码目录为 `chaos-mq`，对外 artifactId 为 `chaos-mq`；核心契约（`com.chaos.mq`）不依赖任何 Spring、JDBC 或 MQ SDK，同时内置可选的 JDBC outbox（`com.chaos.mq.jdbc`）、Kafka（`com.chaos.mq.kafka`）与 RocketMQ（`com.chaos.mq.rocketmq`）适配器（驱动依赖均为 `<optional>true</optional>`）。

| 类型 | 说明 |
| --- | --- |
| `MessageEnvelope` | 标准消息信封（messageId、topic、tag、payload、headers、createdAt） |
| `MessageHeaders` | 统一消息头名：`message-id`、`message-tag` |
| `MessagePublisher` | 真实 MQ 发送端口；失败必须抛出 `MessagePublishException` |
| `OutboxPublisher` | 业务事务内写 outbox 的端口（`ReliableMessagePublisher` 实现） |
| `OutboxMessageRepository` | outbox 仓储端口：claim、`completeClaim`、`deleteSentMessagesBefore` |
| `ReliableMessageDispatcher` | 到期消息派发器（单条隔离、owner 校验、死信） |
| `OutboxDispatchScheduler` | 独立线程的定时派发与清理调度器 |
| `ReliableMessage` / `ReliableMessageStatus` | 可靠消息及状态：PENDING、SENDING、SENT、RETRYING、DEAD_LETTER、CANCELED |
| `RetryBackoffStrategy` / `DeadLetterMessageHandler` | 重试退避、死信处理扩展点；默认 `LoggingDeadLetterMessageHandler` |
| `IdempotentMessageConsumer` | 两段式（PROCESSING/DONE）幂等消费包装 |
| `ContextRestoringMessageConsumer` | 消费期间还原 trace、租户、用户上下文 |
| `MessageRetryLaterException` | 并发重复投递时要求 MQ 稍后重投 |
| `ReliableMessageConsumerFactory` | 按 `chaos.mq.consumer.*` 把业务消费逻辑包装为“上下文还原 + 幂等”的消费者 |
| `KafkaMessageConsumerAdapter` / `RocketMqMessageConsumerAdapter` | 把 `ConsumerRecord` / `MessageExt` 还原为 `MessageEnvelope` 后交给消费者 |

## 依赖方式

业务应用使用 `chaos-mq-starter`；domain/application 只需接口时依赖 `chaos-mq`。

```xml
<dependency>
    <groupId>com.chaos</groupId>
    <artifactId>chaos-mq-starter</artifactId>
</dependency>
```

## 可靠消息（outbox）链路

```text
业务事务 ──► OutboxPublisher.publish()  ──► chaos_mq_outbox (PENDING)
                                               │
OutboxDispatchScheduler（每个实例一个线程）       ▼
   └► ReliableMessageDispatcher.dispatchDueMessages()
        1. claimDueMessages：条件 UPDATE 抢占为 SENDING（含 claim 超时回收，回收计入 retry_times）
        2. MessagePublisher.publish：同步等待 broker 确认，失败抛异常
        3. completeClaim：仅当 status=SENDING 且 claim_owner=本实例 时回写 SENT / RETRYING / DEAD_LETTER
   └► purgeSentMessages：按保留期分批删除 SENT
```

业务代码按架构风格有三种标准写法，**DDD 服务推荐写法 A，传统分层服务推荐写法 B**：

**写法 A（DDD 推荐）：领域事件 + 转换器（支持 1 对多扇出） + `OutboxIntegrationEventRelay`**。应用服务不拼装消息、不感知主题；对外集成事件放在服务的 `*-api` 模块，作为消费方依赖的契约。同一个 `DomainEvent` 可以注册**多个** `IntegrationEventConverter` Bean，`OutboxIntegrationEventRelay` 会在同一本地事务内将它们扇出投递到多个目标 Topic。

```java
// order-server：领域事件 → 对外集成事件的转换器（基础设施层）
@Component
public class OrderCreatedIntegrationEventConverter
        implements IntegrationEventConverter<OrderCreatedEvent, OrderCreatedIntegrationEvent> {

    @Override public Class<OrderCreatedEvent> domainEventType() { return OrderCreatedEvent.class; }

    @Override public String destination() { return OrderCreatedIntegrationEvent.TOPIC; }

    @Override public OrderCreatedIntegrationEvent convert(OrderCreatedEvent e) {
        return new OrderCreatedIntegrationEvent(
                e.eventId(), e.aggregateId(), e.tenantId(), e.buyerId(), e.amount(), e.occurredAt());
    }
}

// 应用服务：与业务数据同一个本地事务写入 outbox
transactionExecutor.execute(() -> {
    Order saved = orderRepository.save(Order.create(...));
    eventRelay.relay(saved);   // 进程内订阅者在提交后收到领域事件；全部匹配的集成事件在事务内扇出写入 outbox
    return OrderResult.from(saved);
});
```

`chaos-mq-starter` 与 `chaos-application-starter` 同时存在时，`IntegrationEventOutboxPort` 自动适配到 `OutboxPublisher`（Outbox 持久化同时记录 `PAYLOAD_TYPE` 并在派发时强类型还原载荷，保证消息体结构稳定）。注册了 `IntegrationEventConverter` 却没有 Outbox 端口时，`OutboxIntegrationEventRelay` 启动即抛出 `ChaosDiagnosticException`，不会静默丢弃事件。

**写法 B（传统分层 `LAYERED` 推荐）：直接注入 `IntegrationEventPublisher`**（`com.chaos.service.event.IntegrationEventPublisher`），无需构造 `AggregateRoot` 或内部 `DomainEvent`，在 `@Transactional` 本地事务内直接将 `IntegrationEvent` 写入 Outbox：

```java
@Transactional(rollbackFor = Exception.class)
public CustomerVO createCustomer(CreateCustomerDTO dto) {
    customerMapper.insert(entity);
    integrationEventPublisher.publish(
            CustomerRegisteredIntegrationEvent.TOPIC,
            new CustomerRegisteredIntegrationEvent(UUID.randomUUID().toString(), entity.getId(), tenantId));
    return converter.toVO(entity);
}
```

**写法 C：底层直接使用 `OutboxPublisher`**，适用于需要自定义底层 `MessageEnvelope` 消息头或 tag 的特殊基础设施场景：

```java
transactionExecutor.execute(() -> {
    orderMapper.insert(entity);
    outboxPublisher.publish(new MessageEnvelope<>(
            messageId, "order.created", "created", payload, Map.of(), Instant.now()));
});
```

完整示例见 `chaos-examples/example-order/order-server` 的 `OrderApplicationService` 与 `OrderOutboxWiringTest`。

## 自动装配

| 自动装配类 | 生效条件 | 注册的 Bean |
| --- | --- | --- |
| `ChaosMqAutoConfiguration` | classpath 有 Kafka / RocketMQ 且存在对应 Template Bean | `MessagePublisher`（`KafkaMessagePublisher` / `RocketMqMessagePublisher`） |
| `ChaosMqAutoConfiguration` | 存在 `JdbcOperations`，`chaos.mq.outbox.enabled=true` | `OutboxMessageRepository`（JDBC） |
| `ChaosMqAutoConfiguration` | 始终 | `ReliableMessageConsumerFactory` |
| `ChaosMqOutboxAutoConfiguration` | 存在 `OutboxMessageRepository` | `OutboxPublisher`、`DeadLetterMessageHandler`（日志）、`RetryBackoffStrategy` |
| `ChaosMqOutboxAutoConfiguration` | 同时存在仓储与 `MessagePublisher`，`chaos.mq.outbox.dispatcher.enabled=true` | `ReliableMessageDispatcher`、`OutboxDispatchLifecycle`（随容器启停的调度器） |
| `ChaosMqOutboxAutoConfiguration` | 存在 `OutboxMessageRepository`，`chaos.mq.outbox.health.enabled=true` | `OutboxHealth`、`OutboxHealthIndicator`（有 Actuator 时）、待派发 gauge（有 Micrometer 时） |

拆成两个自动装配类，是为了让 outbox 的 `@ConditionalOnBean` 能稳定看到基础设施 Bean。
可选中间件相关的 Bean 放在带 `@ConditionalOnClass` 的嵌套配置里，classpath 缺少 Kafka 或 RocketMQ 时不会因方法签名反射失败。

`chaos-mq-starter` 聚合 `chaos-autoconfigure`（mq）与 `chaos-mq`。应用存在 `spring-boot-starter-jdbc` 时会自动启用 JDBC outbox 落库与定时派发；Kafka / RocketMQ SDK 由业务按需引入（`spring-kafka` 或 `rocketmq-spring-boot-starter`）。

## 配置

```yaml
chaos:
  mq:
    publisher:
      send-timeout: 10s          # 等待 broker 确认的超时，超时视为失败
    outbox:
      enabled: true              # 是否注册 JDBC outbox 仓储与写入端
      table-name: chaos_mq_outbox
      claim-timeout: 5m          # SENDING 超过该时间允许其他实例回收，应明显大于 send-timeout
      dispatcher:
        enabled: true            # 同时存在 outbox 仓储和真实 MessagePublisher 时自动运行
        initial-delay: 10s
        interval: 1s             # 两轮派发间隔；满批时会立即继续下一轮
        batch-size: 100
        max-retry-times: 10      # 超过后进入死信
        retry-backoff: 30s
      cleanup:
        enabled: true
        retention: 7d            # SENT 消息保留时长
        interval: 1h
        batch-size: 500
    consumer:
      group: ""                  # 参与幂等键；为空时取 spring.application.name
      idempotent-enabled: true   # 开启时必须有 IdempotentRepository（chaos-redis-starter 提供）
      idempotent-ttl: 1d         # DONE 标记保留时长（幂等窗口），应大于 MQ 最长重投间隔
      processing-ttl: 5m         # PROCESSING 标记 TTL，应大于单条消息最长处理耗时
      kafka-auto-wrap: true      # 自动为 Spring Kafka 监听容器织入上下文还原与消费幂等拦截器
      kafka-error-handler:
        enabled: false           # 按需开启消费重试与死信转发错误处理器
        max-retries: 3
        backoff-interval: 2s
        dead-letter-enabled: true
        dead-letter-suffix: .DLT
```

## 消费端

监听器把原生消息交给适配器，适配器还原 `MessageEnvelope` 后交给 `ReliableMessageConsumerFactory` 包装的消费者。
消息头约定与发布端一致：消息 ID 取 `message-id`（缺失时 Kafka 取 record key、RocketMQ 取 broker 消息 ID），标签取 `message-tag` / RocketMQ tag。

Kafka：

```java
@Component
public class OrderPaidConsumer {

    private final KafkaMessageConsumerAdapter<OrderPaidEvent> adapter;

    public OrderPaidConsumer(ReliableMessageConsumerFactory reliableMessageConsumerFactory, PointsService pointsService) {
        this.adapter = new KafkaMessageConsumerAdapter<>(reliableMessageConsumerFactory.wrap(
                envelope -> pointsService.grant(envelope.payload())));
    }

    @KafkaListener(topics = "order-paid", groupId = "${spring.application.name}")
    public void onMessage(ConsumerRecord<String, OrderPaidEvent> record) {
        adapter.onMessage(record);
    }
}
```

RocketMQ（消息体是字节数组，`RocketMQTemplate` 默认写成 JSON）：

```java
@Component
@RocketMQMessageListener(topic = "order-paid", consumerGroup = "points-service")
public class OrderPaidConsumer implements RocketMQListener<MessageExt> {

    private final RocketMqMessageConsumerAdapter<OrderPaidEvent> adapter;

    public OrderPaidConsumer(ReliableMessageConsumerFactory reliableMessageConsumerFactory,
            PointsService pointsService, ObjectMapper objectMapper) {
        this.adapter = new RocketMqMessageConsumerAdapter<>(
                reliableMessageConsumerFactory.wrap(envelope -> pointsService.grant(envelope.payload())),
                bytes -> readJson(objectMapper, bytes));
    }

    @Override
    public void onMessage(MessageExt message) {
        adapter.onMessage(message);
    }

    private static OrderPaidEvent readJson(ObjectMapper objectMapper, byte[] bytes) {
        try {
            return objectMapper.readValue(bytes, OrderPaidEvent.class);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
```

- **Spring Kafka 自动可靠拦截器（`chaos.mq.consumer.kafka-auto-wrap=true`）**：默认自动为 Spring `@KafkaListener` 容器工厂挂载记录拦截器，透明还原 W3C Trace / 租户 / 用户 / `X-Gray-Tag` 上下文并执行 `IdempotentRepository#acquire` + `release(key, ownerToken)` 消费幂等；配合 `chaos.mq.consumer.kafka-error-handler.enabled=true` 可进一步启用固定退避重试及重试耗尽后自动投递 `<topic>.DLT` 死信队列。若需手工细粒度包装单条 `ConsumerRecord`，也可继续使用下方显式 `KafkaMessageConsumerAdapter` 写法。
- **Kafka 死信重放**：设置 `chaos.mq.consumer.kafka-error-handler.replay-endpoint-enabled=true` 后，在内部管理端口提供 `GET /actuator/chaosMqKafkaDlt/{死信主题}`（待重放条数）与 `POST`（`limit` 默认 100、上限 1000，重发到原主题）。
  - 消息 ID 与业务头不变，进度保存在 `<消费组>-dlt-replay` 的位移中，发送失败时停在该消息，下次继续；不要在多个实例上同时重放同一主题。
  - 重发的消息带原失败消费组，使用框架 Kafka 拦截器的其他消费组会跳过；未使用该拦截器的消费方会再次收到，需自行保证幂等。
- **RocketMQ 自动织入（`chaos.mq.consumer.rocketmq-auto-wrap=true`）**：默认包装所有 `@RocketMQMessageListener` 容器，任意消息体类型都自动还原上下文并做消费幂等；手工使用 `RocketMqMessageConsumerAdapter` 的代码无需修改。
- **幂等键的消费组**：自动织入使用监听器自身的消费组（Kafka `groupId`、RocketMQ `consumerGroup`），同一应用内不同消费组订阅同一 topic 互不影响；手工包装使用 `chaos.mq.consumer.group`。
- **消息仍被其他消费者占用**（如实例崩溃后分区重新分配，占位最长保留 `processing-ttl`）：Kafka 错误处理器每 5 秒重试一次，直到占位完成或到期，不计入重试次数，也不进死信；期间该分区的后续消息会等待。未开启 `kafka-error-handler` 时框架也会注册只增加这一行为的默认处理器。以下情况需自行处理 `MessageRetryLaterException`：自定义了 `CommonErrorHandler`、使用 Kafka 事务、自建的监听容器工厂没有经过 Spring Boot 的 `ConcurrentKafkaListenerContainerFactoryConfigurer`。
- 消费失败必须抛出异常，由 Kafka 容器错误处理器 / RocketMQ 重投；吞掉异常会提交 offset，消息丢失。
- `IdempotentMessageConsumer`：通过 `acquire` 先写短 TTL 的 PROCESSING 持有者令牌标记，失败时通过 `release(key, ownerToken)` 安全释放，业务成功后写 DONE。进程崩溃时 PROCESSING 很快过期，重投可以重新处理；并发重复投递抛 `MessageRetryLaterException`，让 MQ 稍后重投，而不是 ack。幂等 key 为 `mq:[{group}:]{topic}:{messageId}:processing|done`。
- `ContextRestoringMessageConsumer`：从 `X-Trace-Id`、`traceparent`、`X-Tenant-Id`、`X-User-Id`、`X-Gray-Tag` 等消息头还原上下文，消费结束恢复原上下文。MyBatis 租户插件在 `missing-tenant-behavior=deny` 下依赖该上下文。
- 开启幂等但没有 `IdempotentRepository` 时，`wrap` 抛出 `ChaosDiagnosticException`（通常在启动阶段）；只发送不消费的服务不受影响。
- `scripts/chaos create project <name> --template mq-consumer` 生成的工程包含一个可运行的 Kafka 消费者示例。

## 扩展点

- 注册 `MessagePublisher` Bean 替换默认 Kafka/RocketMQ 发布器；实现必须在发送失败时抛出异常。
- 注册 `OutboxMessageRepository` 使用其他存储；支持多实例时必须覆盖 `claimDueMessages(now, limit, claimTimeoutAt)` 和 `completeClaim`。
- 注册 `DeadLetterMessageHandler` 对接告警、死信表或人工补偿；设置 `chaos.mq.outbox.dispatcher.retry-strategy=exponential` 启用指数退避（`retry-backoff` 为首次间隔，`retry-max-backoff` 为上限，`retry-multiplier` 为倍数），或注册 `RetryBackoffStrategy` 自定义。
- 注册 `ReliableMessageDispatcher` 或关闭 `dispatcher.enabled` 后自行调度。

## 注意事项

- 引入 starter 且同时存在 JDBC 与 MQ 时派发器默认运行，需要先创建 outbox 表（见下方 [JDBC Outbox 持久化适配](#jdbc-outbox-持久化适配)）；
  表不存在时派发线程只记录 WARN，不会退出。
- domain / application 层只依赖 `com.chaos.mq` 契约接口，不依赖 JDBC、Kafka 或 RocketMQ SDK。

- 语义是 at-least-once：发布成功但回写失败时，claim 超时后会重发，消费端必须幂等。
- `ReliableMessagePublisher` 只实现 `OutboxPublisher`，不再实现 `MessagePublisher`。旧代码把它注入为 `MessagePublisher` 的地方需要改为注入 `OutboxPublisher`。
- `ReliableMessage.lastError` 会截断到 1024 字符，与表字段一致。
- 消息头默认视为可信（来自内部服务），不要把外部系统可直接投递的 topic 接到 `ContextRestoringMessageConsumer`。

## 积压可观测与 `chaosMqOutboxOps` 死信运维端点

派发器卡住（claim 持有者崩溃、下游 broker 长时间不可用、重试全部耗尽）时消息会不断堆积，框架通过健康检查、双 Gauge 指标与可选运维端点提供完整闭环：

- `OutboxMessageRepository.countByStatus(status)` 统计各状态条数（积压统计包含 `PENDING` + `RETRYING` + `SENDING`）；未实现的旧仓储返回 `-1`，表示“不支持统计”而不是“积压为 0”。
- `OutboxHealth` / `OutboxHealthIndicator`（`reliable.actuate` 适配器包）暴露为 `/actuator/health` 的 `chaosMqOutbox`；积压或死信超过阈值时转为 `DOWN`。
- **治理指标**：`chaos.mq.outbox.pending`（待派发存量 Gauge）、**`chaos.mq.outbox.dead.letter`**（死信存量 Gauge，`ChaosMeterNames.MQ_OUTBOX_DEAD_LETTER`）与 `chaos.mq.outbox.dispatched{outcome=sent|retry|dead}`（Counter）。
- **死信查询、重放与清理端点（`/actuator/chaosMqOutboxOps`）**：默认关闭，显式配置 `chaos.mq.outbox.ops-endpoint.enabled=true` 后在独立内部管理端口（`management.server.port: 9090`）暴露：
  - `GET /actuator/chaosMqOutboxOps?status=DEAD_LETTER&offset=0&limit=50`：查询各状态计数与死信列表；
  - `POST /actuator/chaosMqOutboxOps`（传 `messageId` 单条重放，或传 `limit` 批量重放）：将死信重置为 `PENDING`（`retryTimes=0`）重新派发，解除健康检查死信告警；
  - `DELETE /actuator/chaosMqOutboxOps?olderThan=P7D&limit=500`：归档清理超过保留期的历史死信记录。

```yaml
chaos:
  mq:
    outbox:
      health:
        enabled: true
        pending-threshold: 10000
        dead-letter-threshold: 100
      ops-endpoint:
        enabled: false           # 按需在内部管理端口 9090 开启 /actuator/chaosMqOutboxOps
```

详见 [治理指标与健康检查](../capabilities/metrics.md)。

## JDBC Outbox 持久化适配

`com.chaos.mq.jdbc.JdbcOutboxMessageRepository` 在容器存在 `JdbcOperations` 时自动装配，模块内置四份方言脚本（classpath 路径）：

| 脚本 | 适用数据库 |
| --- | --- |
| `db/chaos-mq-outbox-schema-mysql.sql` | MySQL 8.0+ / MariaDB 10.5+ |
| `db/chaos-mq-outbox-schema-postgresql.sql` | PostgreSQL 12+ |
| `db/chaos-mq-outbox-schema-h2.sql` | H2（本地/测试） |
| `db/chaos-mq-outbox-schema.sql` | 与 H2 版相同，保留给旧引用 |

- 多实例抢占：`claimDueMessages` 使用条件 UPDATE 抢占为 `SENDING` 并写入 `claimed_at`/`claim_owner`，`completeClaim` 仅当 `status=SENDING` 且 `claim_owner=本实例` 时回写终态；`deleteSentMessagesBefore` 先按索引查出一批 `message_id` 再逐条删除。
- 注意：`outbox` 表必须与业务写库处于同一本地事务，且 `claim-timeout` 应明显大于 `chaos.mq.publisher.send-timeout`。

## Kafka 与 RocketMQ 适配

- **Kafka（`com.chaos.mq.kafka.KafkaMessagePublisher`）**：引入 `spring-kafka` 并配置 `spring.kafka.*` 后自动注册。同步等待 `KafkaTemplate#send` future 完成，失败抛 `MessagePublishException` 触发 outbox 重试，自动补齐 W3C Trace 与 `message-id` / `message-tag` 请求头。消费端见 [消费端](#消费端)。
- **RocketMQ（`com.chaos.mq.rocketmq.RocketMqMessagePublisher`）**：引入 `rocketmq-spring-boot-starter` 并配置 `rocketmq.*` 后自动注册。同步调用 `syncSend`，仅 `SendStatus.SEND_OK` 视为成功。消费端见 [消费端](#消费端)。
