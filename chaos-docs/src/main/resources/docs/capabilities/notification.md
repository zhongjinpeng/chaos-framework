# 消息通知

统一的通知发送入口：邮件、Webhook 由框架提供，短信、企业微信、钉钉等与服务商绑定的渠道由业务实现同一接口。

## 组成（chaos-service，包 `com.chaos.service.notify`）

| 类型 | 说明 |
| --- | --- |
| `NotificationService` | 按 `Notification.channel()` 路由到渠道 |
| `Notification` | 渠道、接收方、标题、正文、扩展参数 |
| `NotificationChannel` | 渠道 SPI；注册为 Bean 即生效 |
| `MailNotificationChannel` | `mail`：基于 Spring `JavaMailSender`，配置了 `spring.mail.host` 时注册 |
| `WebhookNotificationChannel` | `webhook`：POST JSON + HMAC-SHA256 签名 |

邮件渠道需要应用引入 `spring-boot-starter-mail`。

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
      webhook-timeout: 5s
      webhook-endpoints:
        ops:
          url: https://hooks.example.com/ops
          secret: ${OPS_WEBHOOK_SECRET}
```

## 使用

```java
notificationService.send(new Notification("mail", List.of(customer.email()), "账单已出", html,
        Map.of("html", "true")));

notificationService.send(new Notification("webhook", List.of("ops"), "库存告警", "SKU-1 低于安全库存", null));
```

Webhook 请求体为 `{"subject","content","attributes","timestamp"}`，请求头 `X-Timestamp`（毫秒）与
`X-Signature = Base64(HMAC-SHA256(secret, timestamp + "\n" + body))`。接收方应校验签名并拒绝时间戳过旧的请求，
校验时可直接使用 `WebhookNotificationChannel.sign(secret, content)`。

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
- 必须送达的通知（如支付成功短信）通过 outbox 发出集成事件，由消费端调用 `NotificationService`；发送失败时抛出异常，
  依靠 MQ 重投重试，消费幂等保证不重复发送。
- 一个 Webhook 通知有多个端点时逐个发送，任一失败即抛出异常，已成功的端点不会撤回；重试会让已成功的端点再收到一次，接收方应按内容去重。
