package com.chaos.service.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushMessage;
import com.chaos.service.retry.SpringRetryExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.retry.support.RetryTemplate;

/**
 * 通知渠道与路由测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class NotificationServiceTest {

    @AfterEach
    void tearDown() {
        RequestContext.clear();
    }

    @Test
    void shouldCountSentAndFailedNotificationsPerChannel() {
        List<String> recorded = new ArrayList<>();
        NotificationChannel ok = new FixedChannel("sms", false);
        NotificationChannel broken = new FixedChannel("mail", true);
        NotificationService notificationService = new NotificationService(List.of(ok, broken),
                (name, tags) -> recorded.add(name + String.join(",", tags)));

        notificationService.send(new Notification("sms", List.of("13800000000"), "s", "c", Map.of()));
        assertThatThrownBy(() -> notificationService.send(new Notification("mail", List.of("a@acme.com"), "s", "c",
                Map.of()))).isInstanceOf(IllegalStateException.class);

        assertThat(recorded).containsExactly("chaos.notificationschannel,sms,outcome,sent",
                "chaos.notificationschannel,mail,outcome,failed");
    }

    private record FixedChannel(String name, boolean failing) implements NotificationChannel {

        @Override
        public void send(Notification notification) {
            if (failing) {
                throw new IllegalStateException("smtp down");
            }
        }
    }

    @Test
    void webhookShouldPostSignedJson() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> signature = new AtomicReference<>();
        AtomicReference<String> timestamp = new AtomicReference<>();
        AtomicReference<String> idempotencyKey = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            try (InputStream input = exchange.getRequestBody()) {
                body.set(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            signature.set(exchange.getRequestHeaders().getFirst("X-Signature"));
            timestamp.set(exchange.getRequestHeaders().getFirst("X-Timestamp"));
            idempotencyKey.set(exchange.getRequestHeaders().getFirst(ChaosHeaders.IDEMPOTENCY_KEY));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            WebhookNotificationChannel webhook = new WebhookNotificationChannel(
                    Map.of("ops", new WebhookNotificationChannel.Endpoint(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/hook"), "hook-secret")),
                    new ObjectMapper(), Duration.ofSeconds(5), Clock.systemUTC());
            NotificationService notificationService = new NotificationService(List.of(webhook));

            notificationService.send(new Notification("webhook", List.of("ops"), "库存告警", "SKU-1 低于安全库存",
                    Map.of("level", "warn", "idempotencyKey", "alert-sku-1")));

            assertThat(body.get()).contains("\"subject\":\"库存告警\"").contains("\"level\":\"warn\"");
            assertThat(idempotencyKey.get()).isEqualTo("alert-sku-1");
            assertThat(signature.get())
                    .isEqualTo(WebhookNotificationChannel.sign("hook-secret", timestamp.get() + "\n" + body.get()));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void webhookShouldFailOnUnknownEndpointOrErrorStatus() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            WebhookNotificationChannel webhook = new WebhookNotificationChannel(
                    Map.of("ops", new WebhookNotificationChannel.Endpoint(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/hook"), "s")),
                    new ObjectMapper(), Duration.ofSeconds(5), Clock.systemUTC());

            assertThatThrownBy(() -> webhook.send(new Notification("webhook", List.of("ops"), "t", "c", null)))
                    .isInstanceOf(NotificationException.class).hasMessageContaining("500");
            assertThatThrownBy(() -> webhook.send(new Notification("webhook", List.of("missing"), "t", "c", null)))
                    .isInstanceOf(NotificationException.class).hasMessageContaining("not configured");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mailShouldBuildMessageAndWrapFailures() throws Exception {
        List<MimeMessage> sent = new ArrayList<>();
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl() {
            @Override
            public void send(MimeMessage mimeMessage) {
                sent.add(mimeMessage);
            }
        };
        mailSender.setSession(Session.getInstance(new Properties()));
        MailNotificationChannel mail = new MailNotificationChannel(mailSender, "noreply@example.com");

        mail.send(new Notification("mail", List.of("a@example.com", "b@example.com"), "账单", "<b>本月账单</b>",
                Map.of("html", "true")));

        MimeMessage message = sent.get(0);
        assertThat(message.getSubject()).isEqualTo("账单");
        assertThat(message.getRecipients(Message.RecipientType.TO)).hasSize(2);
        assertThat(message.getFrom()[0].toString()).isEqualTo("noreply@example.com");

        JavaMailSenderImpl failing = new JavaMailSenderImpl() {
            @Override
            public void send(MimeMessage mimeMessage) {
                throw new MailSendException("smtp down");
            }
        };
        failing.setSession(Session.getInstance(new Properties()));
        assertThatThrownBy(() -> new MailNotificationChannel(failing, null)
                .send(new Notification("mail", List.of("a@example.com"), "s", "c", null)))
                .isInstanceOf(NotificationException.class).hasMessageContaining("smtp down");
    }

    @Test
    void unknownChannelShouldBeRejected() {
        NotificationService notificationService = new NotificationService(List.of());

        assertThatThrownBy(() -> notificationService.send(new Notification("sms", List.of("138"), null, "c", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("sms");
    }

    @Test
    void shouldSupportPushChannelRetryWithStableIdempotencyKeyAndAsyncContextPropagation() throws Exception {
        // 1. PushNotificationChannel 站内实时推送（定向用户 + 租户广播）
        LocalPushRelay pushRelay = new LocalPushRelay();
        List<PushMessage> pushed = new CopyOnWriteArrayList<>();
        pushRelay.subscribe(pushed::add);
        PushNotificationChannel pushChannel = new PushNotificationChannel(pushRelay, new ObjectMapper());

        // 2. RetryExecutor 重试期间保持同一 Idempotency-Key
        AtomicInteger webhookAttempts = new AtomicInteger();
        List<String> observedIdempotencyKeys = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/flaky", exchange -> {
            observedIdempotencyKeys.add(exchange.getRequestHeaders().getFirst(ChaosHeaders.IDEMPOTENCY_KEY));
            int attempt = webhookAttempts.incrementAndGet();
            exchange.sendResponseHeaders(attempt < 2 ? 503 : 200, -1);
            exchange.close();
        });
        server.start();
        try {
            WebhookNotificationChannel webhook = new WebhookNotificationChannel(
                    Map.of("ops", new WebhookNotificationChannel.Endpoint(
                            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/flaky"), "sec")),
                    new ObjectMapper(), Duration.ofSeconds(5), Clock.systemUTC());
            SpringRetryExecutor retryExecutor = new SpringRetryExecutor(
                    RetryTemplate.builder().maxAttempts(3).noBackoff().build(), 3, 0L);
            NotificationService service = new NotificationService(
                    List.of(pushChannel, webhook), null, retryExecutor, null);

            service.send(new Notification("webhook", List.of("ops"), "告警", "重试恢复", Map.of()));
            assertThat(webhookAttempts.get()).isEqualTo(2);
            assertThat(observedIdempotencyKeys).hasSize(2);
            assertThat(observedIdempotencyKeys.get(0))
                    .isNotBlank()
                    .isEqualTo(observedIdempotencyKeys.get(1));

            // 3. sendAsync 异步执行自动传播租户上下文到 PushNotificationChannel
            RequestContext.setTenantId("tenant-push");
            service.sendAsync(new Notification(
                            "push",
                            List.of("u-100", PushNotificationChannel.BROADCAST_RECIPIENT),
                            "审批待办",
                            "您有一条新的流程任务",
                            Map.of("event", "todo_assigned", "eventId", "evt-1")))
                    .get(5, TimeUnit.SECONDS);

            assertThat(pushed).hasSize(2);
            assertThat(pushed.get(0).tenantId()).isEqualTo("tenant-push");
            assertThat(pushed.get(0).userId()).isEqualTo("u-100");
            assertThat(pushed.get(0).event()).isEqualTo("todo_assigned");
            assertThat(pushed.get(0).id()).isEqualTo("evt-1");
            assertThat(pushed.get(0).data()).contains("审批待办");
            assertThat(pushed.get(1).userId()).isNull();
        } finally {
            server.stop(0);
        }
    }
}
