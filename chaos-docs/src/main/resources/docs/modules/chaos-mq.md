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
| `OutboxMessageRoute` | 本地投递路由：命中的主题在本进程处理，不发往 MQ；[可靠通知](../capabilities/notification.md) 用它发送 |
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
        1. claimDueMessages：SKIP LOCKED 短事务或条件 UPDATE 抢占为 SENDING（含 claim 超时回收，回收计入 retry_times；
           有 ordering_key 列时同键同时最多一条在途）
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
| `ChaosMqOutboxAutoConfiguration` | 存在仓储，且有 `MessagePublisher` 或 `OutboxMessageRoute`，`chaos.mq.outbox.dispatcher.enabled=true` | `ReliableMessageDispatcher`、`OutboxDispatchLifecycle`（随容器启停的调度器） |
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
      claim-strategy: auto       # auto | skip-locked | conditional-update，见下文“多实例抢占”
      strict-ordering: true      # 表中有 ordering_key 列时按 chaos-ordering-key 严格顺序派发
      dispatcher:
        enabled: true            # 同时存在 outbox 仓储和真实 MessagePublisher 时自动运行
        initial-delay: 10s
        interval: 1s             # 两轮派发间隔；上一轮抢到消息时会立即继续下一轮
        batch-size: 100
        concurrency: 1           # 单实例并行发送数；同一顺序键的消息仍按顺序发送
        max-retry-times: 10      # 超过后进入死信
        retry-backoff: 30s
      cleanup:
        enabled: true
        retention: 7d            # SENT 消息保留时长
        interval: 1h
        batch-size: 500
    consumer:
      group: ""                  # 参与幂等键；为空时取 spring.application.name
      inbox:
        enabled: false           # 开启后去重记录与业务数据在同一事务提交，见“消费端 Inbox”
        table-name: chaos_mq_inbox
        retention: 30d           # 去重记录保留时长，应大于消息最长重投与人工重放的间隔
        cleanup-interval: 1h
        cleanup-batch-size: 500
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
消息头约定与发布端一致：消息 ID 取 `message-id`（缺失时 Kafka 取 `kafka:<topic>-<partition>@<offset>`、RocketMQ 取 broker 消息 ID；Kafka 不用 record key，因为同一业务键的多条消息共用一个 key），标签取 `message-tag` / RocketMQ tag。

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
- **RocketMQ 死信查看与重放**：重试耗尽的消息由 broker 写入 `%DLQ%<消费组>`。设置 `chaos.mq.consumer.rocketmq-dead-letter.replay-endpoint-enabled=true` 后，在内部管理端口提供 `GET /actuator/chaosMqRocketDlq/{消费组}`（各队列待重放条数与消息摘要，`limit` 默认 20、上限 200）与 `POST`（`limit` 默认 100、上限 1000，重发到原 topic）。重发的消息保留消息体、标签、业务键、业务头与消息 ID，并带上目标消费组，其他消费组经自动织入消费时跳过；重放进度保存在独立消费组（`replay-group`，默认 `<应用名>-dlq-replay`），发送失败时停在该消息。RocketMQ 4.x 的死信 topic 默认只有写权限，需先用 `mqadmin updateTopicPerm` 加读权限。
- **Kafka 死信重放**：设置 `chaos.mq.consumer.kafka-error-handler.replay-endpoint-enabled=true` 后，在内部管理端口提供 `GET /actuator/chaosMqKafkaDlt/{死信主题}`（待重放条数）与 `POST`（`limit` 默认 100、上限 1000，重发到原主题）。
  - 消息 ID 与业务头不变，进度保存在 `<消费组>-dlt-replay` 的位移中，发送失败时停在该消息，下次继续；不要在多个实例上同时重放同一主题。
  - 重发的消息带原失败消费组，使用框架 Kafka 拦截器的其他消费组会跳过；未使用该拦截器的消费方会再次收到，需自行保证幂等。
- **RocketMQ 自动织入（`chaos.mq.consumer.rocketmq-auto-wrap=true`）**：默认包装所有 `@RocketMQMessageListener` 容器，任意消息体类型都自动还原上下文并做消费幂等；手工使用 `RocketMqMessageConsumerAdapter` 的代码无需修改。
- **幂等键的消费组**：自动织入使用监听器自身的消费组（Kafka `groupId`、RocketMQ `consumerGroup`），同一应用内不同消费组订阅同一 topic 互不影响；手工包装使用 `chaos.mq.consumer.group`。
- **消息仍被其他消费者占用**（如实例崩溃后分区重新分配，占位最长保留 `processing-ttl`）：Kafka 错误处理器每 5 秒重试一次，直到占位完成或到期，不计入重试次数，也不进死信；期间该分区的后续消息会等待。未开启 `kafka-error-handler` 时框架也会注册只增加这一行为的默认处理器。以下情况需自行处理 `MessageRetryLaterException`：自定义了 `CommonErrorHandler`、使用 Kafka 事务、自建的监听容器工厂没有经过 Spring Boot 的 `ConcurrentKafkaListenerContainerFactoryConfigurer`。
- 消费失败必须抛出异常，由 Kafka 容器错误处理器 / RocketMQ 重投；吞掉异常会提交 offset，消息丢失。
- `IdempotentMessageConsumer`：通过 `acquire` 先写短 TTL 的 PROCESSING 持有者令牌标记，失败时通过 `release(key, ownerToken)` 安全释放，业务成功后写 DONE。进程崩溃时 PROCESSING 很快过期，重投可以重新处理；并发重复投递抛 `MessageRetryLaterException`，让 MQ 稍后重投，而不是 ack。幂等 key 为 `mq:[{group}:]{topic}:{messageId}:processing|done`。
- `ContextRestoringMessageConsumer`：从 `X-Trace-Id`、`traceparent`、`X-Tenant-Id`、`X-User-Id`、`X-Gray-Tag` 等消息头还原上下文，消费结束恢复原上下文。MyBatis 租户插件在 `missing-tenant-behavior=deny` 下依赖该上下文。
- **信任边界**：`X-Tenant-Id` / `X-User-Id` 会驱动 MyBatis 租户改写与数据权限，任何能向 topic 投递消息的一方都可以伪造。Kafka 自动拦截器与 `ReliableMessageConsumerFactory`（含 RocketMQ 自动织入）**默认不还原租户与用户**（4.4.0 起），只有受信的消息才还原，trace 与灰度标签始终还原：

```yaml
chaos:
  mq:
    context-signature:
      secret: ${CHAOS_MQ_CONTEXT_SIGNATURE_SECRET}   # 至少 32 字节；收发同一消息的服务必须一致
      previous-secrets: []                           # 密钥轮换期间保留旧密钥，仅用于验签
    consumer:
      trust-context-headers: true      # false 时一律不还原租户 / 用户
      trusted-topics:                  # 无签名消息的白名单；为空表示不信任任何 topic，* 结尾按前缀匹配，单独的 * 表示全部
        - order.*
        - payment-events
```

  判定顺序：① 配置了签名密钥且消息签名有效 → 受信；② 签名存在但无效 → 不受信（即使 topic 在白名单内，并打 WARN 日志）；③ 没有签名 → 只在 topic 列入 `trusted-topics` 时受信。
  - **上下文签名（推荐）**：配置 `chaos.mq.context-signature.secret` 后，`OutboxPublisher`（写 outbox 时，业务线程上下文仍在）与 Kafka / RocketMQ 发布器自动对"消息 ID + topic + 租户 + 用户"做 HMAC-SHA256 签名，写入消息头 `chaos-context-signature`；消费端用同一个密钥验签。签名绑定消息 ID 与 topic，不能挪用到其他消息或其他 topic；它不覆盖消息体，原消息被原样重投属于正常的重复投递，由消费幂等处理。自定义的 `MessagePublisher` 可注入 `ContextHeaderSigner` Bean 自行调用 `sign`。
  - **topic 白名单**：只列出仅内部服务能写入的 topic。外部系统可直接投递的 topic 不要列入，由业务从可信数据（如按业务单号查库）中自行设置租户。生产模式下配置 `*` 会在启动报告里给出告警。
  - **从旧版本升级**：此前 `trusted-topics` 为空表示全部受信。升级后既没有密钥也没有白名单的消费者读到的 `RequestContext.tenantId()` 为空（启动日志与启动报告会提示）；MyBatis `missing-tenant-behavior=deny` 下 SQL 会被拒绝。按上面两种方式之一补配置；过渡期可临时配置 `trusted-topics: ["*"]` 恢复旧行为。
- 开启幂等但没有 `IdempotentRepository` 时，`wrap` 抛出 `ChaosDiagnosticException`（通常在启动阶段）；只发送不消费的服务不受影响。
- `scripts/chaos create project <name> --template mq-consumer` 生成的工程包含一个可运行的 Kafka 消费者示例。

### 消费端 Inbox（4.4.0+）

**写数据库的消费者推荐开启 Inbox。** 默认的消费幂等（`chaos.mq.consumer.idempotent-enabled=true`，Redis 标记）
只是“尽力去重”，不是事务性的，有两个边界：

| 边界 | 发生条件 | 后果 |
| --- | --- | --- |
| 标记与业务不原子 | 业务事务已提交，写 DONE 标记失败或实例在两者之间崩溃 | 消息重投后业务**再执行一次** |
| 处理中标记会过期 | 单条消息处理耗时超过 `processing-ttl`（默认 5 分钟，不续期） | 另一个消费者拿到同一条消息，**并发执行** |

因此扣款、发积分、改库存这类写库逻辑不能只靠默认幂等。Inbox 把“这条消息处理过”
写进业务库，与业务数据在同一个事务提交或回滚，对本库数据做到只生效一次。

| 消费者做什么 | 推荐配置 |
| --- | --- |
| 写本服务数据库 | `chaos.mq.consumer.inbox.enabled=true` |
| 只调用外部接口 / 写 Redis / 转发消息 | 保持默认幂等，外部调用带幂等键，转发消息写 Outbox |
| 两者都有 | 开启 Inbox 保护写库部分，其余同上 |

1. 执行建表脚本 `db/chaos-mq-inbox-schema-{mysql,postgresql,h2}.sql`。
2. 设置 `chaos.mq.consumer.inbox.enabled=true`，需要 `JdbcTemplate` 与 `PlatformTransactionManager`，缺少时启动失败。
3. 用 `ReliableMessageConsumerFactory.wrap(...)` 包装的消费者自动生效；直接写在 `@KafkaListener` 方法里的逻辑需要自己调用：

```java
@KafkaListener(topics = "order-paid", groupId = "points")
public void onMessage(ConsumerRecord<String, OrderPaidEvent> record) {
    inboxTemplate.executeOnce("points", record.topic(), messageId(record),
            () -> pointsService.grant(record.value()));
}
```

- 重复消息直接跳过并确认；处理失败时去重记录一起回滚，重投后会再次执行。
- 只覆盖同一数据源内的写入。HTTP 调用、Redis 写入、发送消息不在事务内：对外发消息请写 Outbox，外部调用请使用幂等键。
- 业务方法不能用 `REQUIRES_NEW` 另开事务，否则两者不再同时提交。

### 并行派发（4.4.0+）

`chaos.mq.outbox.dispatcher.concurrency` 大于 1 时，一批消息用虚拟线程并行发送，适合 broker 确认延迟较高的场景。
相同顺序键的消息在同一组内依次发送；没有顺序键的消息不保证先后。认领超时过半仍未开始发送的消息会放回队列，避免被其它实例重复发送。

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
- 消息头里的租户 / 用户默认不还原；用 `chaos.mq.context-signature.secret`（签名校验）或 `chaos.mq.consumer.trusted-topics`（topic 白名单）声明受信来源（见 [消费端](#消费端) 的信任边界）。
- outbox 载荷按消息头 `chaos-payload-type` 记录的类名还原。`chaos.mq.outbox.trusted-payload-packages` 可把还原范围限制到指定包前缀（JDK 的集合、字符串、数字、时间类型始终允许），其余类型原样透传 JSON、不实例化类；默认不限制。
- 顺序：设置顺序键（`MessageEnvelope#withOrderingKey` / 消息头 `chaos-ordering-key`）后，同一顺序键的消息进入同一 Kafka 分区（record key）或 RocketMQ 队列（`syncSendOrderly` hashKey）。outbox 表存在可选列 `ordering_key`（新版建表脚本已包含）且 `chaos.mq.outbox.strict-ordering=true`（默认）时，outbox 按同键严格顺序派发，见 [同键严格顺序](#同键严格顺序)；没有该列时 outbox 不保证严格顺序：某条消息发送失败进入 `RETRYING` 时，同键的后续消息不会等待它，多实例派发也可能交错，需要严格顺序时消费端应按业务版本号丢弃过期消息。
- 载荷类型：`PAYLOAD_TYPE` 头总是取自真实载荷类型，调用方传入的同名头会被覆盖。派发实例上载荷类不可加载（滚动发布新旧版本混跑）时，载荷以 `RawJsonPayload` 原样透传：RocketMQ 发布器按字符串发送，Kafka 发布器按 value 序列化器选择写出方式（见 [Kafka 与 RocketMQ 适配](#kafka-与-rocketmq-适配)）；载荷类可加载但 JSON 不兼容时按发送失败退避重试，见 [JDBC Outbox 持久化适配](#jdbc-outbox-持久化适配)。

## 积压可观测与 `chaosMqOutboxOps` 死信运维端点

派发器卡住（claim 持有者崩溃、下游 broker 长时间不可用、重试全部耗尽）时消息会不断堆积，框架通过健康检查、双 Gauge 指标与可选运维端点提供完整闭环：

- `OutboxMessageRepository.countByStatus(status)` 统计各状态条数（积压统计包含 `PENDING` + `RETRYING` + `SENDING`）；未实现的旧仓储返回 `-1`，表示“不支持统计”而不是“积压为 0”。
- `OutboxHealth` / `OutboxHealthIndicator`（`reliable.actuate` 适配器包）暴露为 `/actuator/health` 的 `chaosMqOutbox`；积压或死信超过阈值时转为 `DOWN`。
- **治理指标**：`chaos.mq.outbox.pending`（待派发存量 Gauge）、**`chaos.mq.outbox.dead.letter`**（死信存量 Gauge，`ChaosMeterNames.MQ_OUTBOX_DEAD_LETTER`）与 `chaos.mq.outbox.dispatched{outcome=sent|retry|dead}`（Counter）。
- **死信查询、重放与清理端点（`/actuator/chaosMqOutboxOps`）**：默认关闭，显式配置 `chaos.mq.outbox.ops-endpoint.enabled=true` 后在独立内部管理端口（`management.server.port: 9090`）暴露：
  - `GET /actuator/chaosMqOutboxOps?status=DEAD_LETTER&offset=0&limit=50`：查询各状态计数与死信列表；
  - `POST /actuator/chaosMqOutboxOps`（传 `messageId` 单条重放，或传 `limit` 批量重放）：将死信重置为 `PENDING`（`retryTimes=0`）重新派发，解除健康检查死信告警；
  - `DELETE /actuator/chaosMqOutboxOps?olderThan=P7D&limit=500`：归档清理超过保留期的历史死信记录。`olderThan` 不得小于 `chaos.mq.outbox.ops-endpoint.min-retention`（默认 1 小时），否则返回 400。
  - 重放与清理不区分租户，每次调用都会打一条 WARN 日志（操作、参数、结果、操作人）；该端点应放在独立管理端口并单独授权。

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

- 多实例抢占（`chaos.mq.outbox.claim-strategy`）：
  - `auto`（默认）：容器中存在管理 JdbcTemplate 数据源的事务管理器（`DataSourceTransactionManager` / `JdbcTransactionManager` / JPA、Hibernate 事务管理器，比较前会展开 `TransactionAwareDataSourceProxy` 等代理），且数据库为 PostgreSQL 9.5+（启动后首次抢占时按 `DatabaseMetaData` 探测）时使用 `skip-locked`，否则使用 `conditional-update`。不会退回“唯一的事务管理器”：只有 `KafkaTransactionManager` 等不管理该数据源的事务管理器时，`SELECT ... FOR UPDATE` 会在自动提交下执行、行锁立即失效，此时使用 `conditional-update` 并在启动时输出一次 WARN；
  - **MySQL / MariaDB 不会被 `auto` 选中**：抢占查询同时匹配 `PENDING`/`RETRYING` 与超时的 `SENDING`，并按 `next_retry_at, created_at` 排序，无法按索引顺序读取；InnoDB 会在 filesort 之前锁住所有匹配行（`REPEATABLE READ` 下还有 next-key / 间隙锁）直到短事务提交，积压时会阻塞其他实例的抢占、`completeClaim` 回写以及业务向 outbox 的插入。在 MySQL 上显式配置 `skip-locked` 前，请确认积压规模与隔离级别（`READ COMMITTED` 可去掉间隙锁，但匹配行仍会被锁住）；
  - `skip-locked`：在一个 `REQUIRES_NEW` 短事务内 `SELECT ... FOR UPDATE SKIP LOCKED` 锁定 `limit` 条候选并更新为 `SENDING`，其他实例跳过已锁定的行，多实例不再争抢同一批候选；没有管理 outbox 数据源的事务管理器时启动失败；
  - `conditional-update`：查询 `limit` 的 3 倍作为候选窗口，逐条使用条件 UPDATE 抢占，被其他实例抢走的行直接跳过、继续尝试窗口中后面的行，直到抢满 `limit` 条。所有数据库（含 H2）可用，实例很多时可调小 `batch-size` 降低重复尝试。
  - 两种方式都写入 `claimed_at`/`claim_owner`，且 SKIP LOCKED 模式下仍保留条件 UPDATE，事务管理器与数据源不匹配导致行锁未生效时也不会重复抢占。调度器只要上一轮抢到了消息就继续下一轮（单次调度最多 10 轮）。`completeClaim` 仅当 `status=SENDING` 且 `claim_owner=本实例` 时回写终态；`deleteSentMessagesBefore` 先按索引查出一批 `message_id` 再逐条删除。
- 注意：`outbox` 表必须与业务写库处于同一本地事务，且 `claim-timeout` 应明显大于 `chaos.mq.publisher.send-timeout`。
- 载荷无法还原：抢占时载荷类不可加载的消息以 `RawJsonPayload` 原样透传；载荷类可加载但 JSON 不兼容（滚动发布期间新旧版本字段不一致、JSON 损坏）的消息不会直接进死信，而是按一次发送失败处理——不发送、`retry_times + 1`、按退避推迟 `next_retry_at`（因此不会一直占据候选窗口阻塞其他消息），能读取它的实例会在重试时发送；超过 `max-retry-times` 后经 `DeadLetterMessageHandler` 进入死信，`last_error` 含 `deserialize failed`，表中原始载荷保持不变，修复后可重放。

### 同键严格顺序

outbox 表存在可选列 `ordering_key`（以及主键 `id`）时自动启用，`chaos.mq.outbox.strict-ordering=false` 可关闭：

- 保存消息时把消息头 `chaos-ordering-key` 写入 `ordering_key`（空白视为无键，超过 255 字符截断——截断只会让更多消息串行，不会破坏顺序）；
- 抢占时，只要同一 `ordering_key` 下存在 `id` 更小、状态为 `PENDING` / `RETRYING` / `SENDING` 的消息，后面的消息就不会被抢占：同键同时最多一条在途，前一条重试退避期间后面的消息也会等待；
- 顺序以 `id`（插入顺序，即自增值分配顺序）为准，**不是事务提交顺序**：并发事务分别写入同键消息时，先拿到 `id` 的事务若后提交，抢占时还看不到它，`id` 更大但已提交的消息会先被派发；同一事务内写入的消息按写入顺序。需要按业务先后严格有序时，应保证同键消息由同一事务或串行事务写入；
- 前一条进入 `DEAD_LETTER` 后**不再阻塞**同键后续消息（否则一条毒消息会永久卡住该键并持续堆积）；之后重放这条死信，它会晚于后续消息投递，需要时由消费端按业务版本号处理；
- 吞吐：同键消息逐条串行，每轮派发每个键最多发送一条（上一轮抢到消息时调度器会立即进入下一轮）；无键消息不受影响；
- 没有 `ordering_key` 列时（旧表）行为与旧版本完全一致，`OutboxSchemaVerifier` 也不会因缺少该列报错。

已有表升级（可选）：

```sql
-- MySQL
alter table chaos_mq_outbox add column ordering_key varchar(255) null,
    add key idx_chaos_mq_outbox_ordering (ordering_key, status, id);
-- PostgreSQL / H2
alter table chaos_mq_outbox add column ordering_key varchar(255);
create index if not exists idx_chaos_mq_outbox_ordering on chaos_mq_outbox (ordering_key, status, id);
```

加列前写入的消息 `ordering_key` 为空，不参与严格顺序。仓储在首次保存或抢占时探测列是否存在并缓存结果，加列后需重启实例才会生效。

滚动升级顺序：

1. **先**执行上面的加列 / 加索引 DDL，再发布新版本；
2. 发布时替换**所有**实例：旧版本实例不会写入 `ordering_key`，也不会在抢占时检查同键前序消息，新旧实例混跑期间同键消息仍可能乱序；
3. 列在实例启动后首次访问时探测一次并缓存，运行中才加列的实例需要重启才会启用严格顺序。

## Kafka 与 RocketMQ 适配

- **Kafka（`com.chaos.mq.kafka.KafkaMessagePublisher`）**：引入 `spring-kafka` 并配置 `spring.kafka.*` 后自动注册。同步等待 `KafkaTemplate#send` future 完成，失败抛 `MessagePublishException` 触发 outbox 重试，自动补齐 W3C Trace 与 `message-id` / `message-tag` 请求头。record key 为顺序键 `chaos-ordering-key`，未设置时为 messageId。**行为变化**：设置了顺序键的消息，record key 不再是 messageId——使用 compacted topic 的主题会按顺序键压缩（同键只保留最新一条），以 record key 作为消息 ID / 幂等键的消费者应改读 `message-id` 头。`RawJsonPayload` 载荷按 value 序列化器写出：`StringSerializer`（Spring Boot 默认）发送 JSON 文本，`ByteArraySerializer` 发送 UTF-8 字节，关闭类型头（`spring.json.add.type.headers=false`）的 `JsonSerializer` 原样写出 JSON；开启类型头的 `JsonSerializer` 会把 `__TypeId__` 写成 `com.chaos.mq.RawJsonPayload` 导致消费端无法反序列化，因此该次发送按失败重试，交给能加载载荷类的实例发送。消费端见 [消费端](#消费端)。
- **RocketMQ（`com.chaos.mq.rocketmq.RocketMqMessagePublisher`）**：引入 `rocketmq-spring-boot-starter` 并配置 `rocketmq.*` 后自动注册。同步调用 `syncSend`（设置了顺序键时为 `syncSendOrderly`，以顺序键为 hashKey），`SEND_OK` 视为成功；`FLUSH_SLAVE_TIMEOUT`、`SLAVE_NOT_AVAILABLE` 时消息已写入主节点并会被消费，同样按已发送处理并打 WARN 日志（重试只会产生重复消息）；`FLUSH_DISK_TIMEOUT` 等其余状态按失败重试。消费端见 [消费端](#消费端)。
