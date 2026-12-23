# 消息通知

统一的通知发送入口：邮件、HMAC 签名 Webhook 与站内 SSE 实时推送由框架提供，短信、企业微信、钉钉等与服务商绑定的渠道由业务实现同一接口。

## 组成（chaos-service，包 `com.chaos.service.notify`）

| 类型 | 说明 |
| --- | --- |
| `NotificationService` | 按 `Notification.channel()` 路由到渠道，内置可选退避重试与 `chaos.notifications` 指标埋点 |
| `Notification` | 渠道、接收方、标题、正文、扩展参数 |
| `NotificationOutbox` | 可靠发送的保存端口，开启 `outbox-enabled` 后由框架实现 |
| `NotificationChannel` | 渠道 SPI；注册为 Bean 即生效 |
| `MailNotificationChannel` | `mail`：基于 Spring `JavaMailSender`，配置了 `spring.mail.host` 时注册；每个接收方单独一封 |
| `WebhookNotificationChannel` | `webhook`：POST JSON + HMAC-SHA256 签名（支持 `idempotencyKey` 请求头） |
| `SignedWebhookClient` / `WebhookSignature` | 发送自定义请求体的签名 Webhook；接收方校验签名与时间戳 |
| `PushNotificationChannel` | `push`：对接 `PushRelay`（单实例本地转发或多实例 Redis Pub/Sub）向在线 SSE 连接实时推送站内通知 |

邮件渠道需要应用引入 `spring-boot-starter-mail`；站内推送渠道在开启 `chaos.web.push.enabled=true`（存在 `PushRelay` Bean）且 `chaos.service.notify.push-enabled=true` 时自动注册。

## 配置

```yaml
spring:
  mail:
    host: smtp.example.com
    username: ${SMTP_USER}
    password: ${SMTP_PASSWORD}

chaos:
  service:
    notify:
      mail-from: noreply@example.com
      push-enabled: true           # 存在 PushRelay 时自动注册 push 站内通知渠道
      retry-enabled: false         # 是否开启渠道发送失败自动重试
      max-attempts: 3              # 开启重试后的最大尝试次数
      backoff-ms: 200              # 重试退避间隔（毫秒）
      outbox-enabled: false        # 是否启用可靠发送 sendReliably，需要 chaos-mq 与 outbox 表
      webhook-timeout: 5s
      webhook-endpoints:
        ops:
          url: https://hooks.example.com/ops
          secret: ${OPS_WEBHOOK_SECRET}
```

## 使用

```java
// 1. 邮件通知
notificationService.send(new Notification("mail", List.of(customer.email()), "账单已出", html,
        Map.of("html", "true")));

// 2. 签名 Webhook 通知
notificationService.send(new Notification("webhook", List.of("ops"), "库存告警", "SKU-1 低于安全库存",
        Map.of("idempotencyKey", "stock-alert-" + alertId)));

// 3. 站内 SSE 实时推送（接收方传用户 ID 列表；传 "*" 表示向当前租户全部在线用户广播）
notificationService.send(new Notification("push", List.of(assigneeUserId), "新审批待办", "报销单 EXP-102 待您审批",
        Map.of("event", "todo-assigned", "eventId", "evt-" + taskId)));
```

Webhook 请求体为 `{"subject","content","attributes","timestamp"}`，请求头 `X-Timestamp`（毫秒）与
`X-Signature = Base64(HMAC-SHA256(secret, timestamp + "\n" + body))`。接收方应校验签名并拒绝时间戳过旧的请求，
Java 接收方直接调用 `WebhookSignature.verify(secret, timestamp, signature, body, tolerance, clock)`，`body` 必须是请求体原文。

自定义渠道（以短信为例）：

```java
@Component
public class AliyunSmsChannel implements NotificationChannel {

    @Override
    public String name() {
        return "sms";
    }

    @Override
    public void send(Notification notification) {
        // 调用服务商 SDK；模板编号与参数放在 notification.attributes() 中；失败抛出 NotificationException
    }
}
```

## 可靠性

- `send` 是同步调用，失败抛出 `NotificationException`。在事务中触发的通知放到事务提交后发送
  （注入 `TransactionalSideEffects` 后调用 `afterCommit`），否则事务回滚了通知却已发出。
- 必须送达的通知（如支付成功短信）在业务事务内调用 `sendReliably`：

  ```java
  transactionExecutor.execute(() -> {
      orderRepository.save(order);
      notificationService.sendReliably(new Notification("sms", List.of(mobile), "支付成功", text, Map.of()));
  });
  ```

  通知与业务数据在同一事务写入 outbox，回滚则不发送；提交后由派发器在本进程内发送，不需要 Kafka 或 RocketMQ。
  每个接收方单独保存和重试，次数与退避沿用 `chaos.mq.outbox.dispatcher.*`，超过后进入死信。
  - 前提：引入 `chaos-mq-starter`、建好 outbox 表，并设置 `chaos.service.notify.outbox-enabled=true`。
  - 投递语义是至少一次，接收方用幂等键去重。
  - 接收方与正文明文保存在 outbox 表，不要用它发送验证码。
  - 没有接入 Kafka / RocketMQ 时，开启后派发器会随之启动，其他主题的消息因没有发布器会重试后进入死信；
    不要与“只写入、等待以后接入 MQ”的集成事件混用。
  - 不要同时开启 `retry-enabled`，否则每次派发内部还会再重试多次。
- `sendAsync` 优先使用 `applicationTaskExecutor`，其次是唯一（或 `@Primary`）的执行器，都没有时使用虚拟线程；进程退出时未完成的发送会丢失。
- 一个 Webhook 通知有多个端点时逐个发送，任一失败即抛出异常，已成功的端点不会撤回；重试会让已成功的端点再收到一次，接收方应按内容去重。
