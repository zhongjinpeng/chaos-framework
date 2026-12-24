package com.chaos.service.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushMessage;
import com.chaos.service.retry.SpringRetryExecutor;
import tools.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.time.ZoneOffset;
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
            public void send(MimeMessage... mimeMessages) {
                sent.addAll(List.of(mimeMessages));
            }
        };
        mailSender.setSession(Session.getInstance(new Properties()));
        MailNotificationChannel mail = new MailNotificationChannel(mailSender, "noreply@example.com");

        mail.send(new Notification("mail", List.of("a@example.com", "b@example.com"), "账单", "<b>本月账单</b>",
                Map.of("html", "true")));

        MimeMessage message = sent.get(0);
        assertThat(message.getSubject()).isEqualTo("账单");
        assertThat(sent).as("每个接收方单独一封，彼此看不到地址").hasSize(2);
        assertThat(sent).extracting(item -> item.getAllRecipients()[0].toString())
                .containsExactly("a@example.com", "b@example.com");
        assertThat(message.getRecipients(Message.RecipientType.TO)).hasSize(1);
        assertThat(message.getFrom()[0].toString()).isEqualTo("noreply@example.com");

        JavaMailSenderImpl failing = new JavaMailSenderImpl() {
            @Override
            public void send(MimeMessage... mimeMessages) {
                throw new MailSendException("550 rejected: a@example.com");
            }
        };
        failing.setSession(Session.getInstance(new Properties()));
        assertThatThrownBy(() -> new MailNotificationChannel(failing, null)
                .send(new Notification("mail", List.of("a@example.com"), "s", "c", null)))
                .isInstanceOf(NotificationException.class)
                .hasMessageContaining("MailSendException")
                .hasMessageNotContaining("a@example.com")
                .hasRootCauseMessage("550 rejected: a@example.com");
    }

    @Test
    void pushWithoutEventIdShouldGetOneSoClientsCanResume() {
        LocalPushRelay relay = new LocalPushRelay();
        List<PushMessage> pushed = new ArrayList<>();
        relay.subscribe(pushed::add);

        new PushNotificationChannel(relay).send(new Notification("push", List.of("u1"), "t", "c",
                Map.of("tenantId", "t1")));

        assertThat(pushed).singleElement().satisfies(message -> assertThat(message.id()).isNotBlank());
    }

    /**
     * 并发已满时排队，排队也满时拒绝并计入指标；名额释放后排队的通知按顺序发出，全程不超过并发上限。
     */
    @Test
    void asyncShouldBoundConcurrencyQueueAndRejectOverflow() throws Exception {
        java.util.concurrent.CountDownLatch twoSending = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AtomicInteger sending = new AtomicInteger();
        AtomicInteger maxSending = new AtomicInteger();
        List<String> sent = new CopyOnWriteArrayList<>();
        List<String> recorded = new CopyOnWriteArrayList<>();
        NotificationChannel channel = new NotificationChannel() {
            @Override
            public String name() {
                return "sms";
            }

            @Override
            public void send(Notification notification) {
                maxSending.accumulateAndGet(sending.incrementAndGet(), Math::max);
                twoSending.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("release latch timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                } finally {
                    sending.decrementAndGet();
                }
                sent.add(notification.content());
            }
        };
        NotificationService service = new NotificationService(List.of(channel),
                (name, tags) -> recorded.add(String.join(",", tags)), null, null, null,
                new NotificationService.AsyncLimits(2, 2));

        List<java.util.concurrent.CompletableFuture<Void>> accepted = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            accepted.add(service.sendAsync(new Notification("sms", List.of("138"), null, "n" + i, null)));
        }
        assertThat(twoSending.await(5, TimeUnit.SECONDS)).isTrue();
        java.util.concurrent.CompletableFuture<Void> rejected =
                service.sendAsync(new Notification("sms", List.of("138"), null, "n5", null));

        assertThat(rejected).isCompletedExceptionally();
        assertThatThrownBy(rejected::join).hasCauseInstanceOf(NotificationRejectedException.class);
        assertThat(recorded).containsExactly("channel,sms,outcome,rejected");
        assertThat(accepted).noneMatch(java.util.concurrent.CompletableFuture::isDone);

        release.countDown();
        for (java.util.concurrent.CompletableFuture<Void> future : accepted) {
            future.get(5, TimeUnit.SECONDS);
        }
        assertThat(sent).containsExactlyInAnyOrder("n1", "n2", "n3", "n4");
        assertThat(maxSending.get()).isEqualTo(2);
        // 名额已全部归还：之后的异步发送不再被拒绝
        service.sendAsync(new Notification("sms", List.of("138"), null, "n6", null)).get(5, TimeUnit.SECONDS);
        assertThat(sent).contains("n6");
    }

    /**
     * 执行器拒绝任务时句柄失败并归还名额，不会让后续发送永久排队。
     */
    @Test
    void asyncShouldReleaseSlotWhenExecutorRejects() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        java.util.concurrent.Executor flaky = command -> {
            if (calls.getAndIncrement() == 0) {
                throw new java.util.concurrent.RejectedExecutionException("pool shut down");
            }
            command.run();
        };
        NotificationService service = new NotificationService(List.of(new FixedChannel("sms", false)), null, null,
                flaky, null, new NotificationService.AsyncLimits(1, 0));

        assertThat(service.sendAsync(new Notification("sms", List.of("138"), null, "c", null)))
                .isCompletedExceptionally();
        service.sendAsync(new Notification("sms", List.of("138"), null, "c", null)).get(5, TimeUnit.SECONDS);
        assertThatThrownBy(() -> new NotificationService.AsyncLimits(0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationService.AsyncLimits(1, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void asyncWithoutExecutorShouldNotUseCommonPool() throws Exception {
        AtomicReference<Thread> worker = new AtomicReference<>();
        NotificationService service = new NotificationService(List.of(new NotificationChannel() {
            @Override
            public String name() {
                return "sms";
            }

            @Override
            public void send(Notification notification) {
                worker.set(Thread.currentThread());
            }
        }));

        service.sendAsync(new Notification("sms", List.of("138"), null, "c", null)).get(5, TimeUnit.SECONDS);

        assertThat(worker.get().isVirtual()).isTrue();
    }

    @Test
    void reliableSendShouldSaveOneMessagePerRecipient() {
        List<Notification> saved = new ArrayList<>();
        NotificationService service = new NotificationService(List.of(new FixedChannel("sms", true)), null, null, null,
                saved::add);

        service.sendReliably(new Notification("sms", List.of("138", "139"), "s", "c", Map.of("k", "v")));

        assertThat(saved).extracting(Notification::recipients).containsExactly(List.of("138"), List.of("139"));
        assertThat(saved).allSatisfy(item -> assertThat(item.attributes()).containsEntry("k", "v")
                .containsKey(WebhookNotificationChannel.ATTR_IDEMPOTENCY_KEY));
        assertThatThrownBy(() -> service.sendReliably(new Notification("mail", List.of("a"), "s", "c", null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotificationService(List.of(new FixedChannel("sms", false)))
                .sendReliably(new Notification("sms", List.of("138"), "s", "c", null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("outbox-enabled");
    }

    @Test
    void webhookSignatureShouldRejectTamperedOrExpiredRequests() {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(1_000_000), ZoneOffset.UTC);
        Duration tolerance = Duration.ofSeconds(300);
        String signature = WebhookSignature.sign("secret", "1000000", "{}");

        assertThat(WebhookSignature.verify("secret", "1000000", signature, "{}", tolerance, clock)).isTrue();
        assertThat(WebhookSignature.verify("secret", "1000000", signature, "{ }", tolerance, clock)).isFalse();
        assertThat(WebhookSignature.verify("other", "1000000", signature, "{}", tolerance, clock)).isFalse();
        assertThat(WebhookSignature.verify("secret", "abc", signature, "{}", tolerance, clock)).isFalse();
        assertThat(WebhookSignature.verify("secret", null, null, "{}", tolerance, clock)).isFalse();
        String expired = WebhookSignature.sign("secret", "600000", "{}");
        assertThat(WebhookSignature.verify("secret", "600000", expired, "{}", tolerance, clock)).isFalse();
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
