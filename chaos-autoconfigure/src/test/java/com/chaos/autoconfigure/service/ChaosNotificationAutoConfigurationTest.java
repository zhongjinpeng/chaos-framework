package com.chaos.autoconfigure.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.core.push.LocalPushRelay;
import com.chaos.core.push.PushRelay;
import com.chaos.service.notify.MailNotificationChannel;
import com.chaos.service.notify.Notification;
import com.chaos.service.notify.NotificationService;
import com.chaos.service.notify.PushNotificationChannel;
import com.chaos.service.notify.WebhookNotificationChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 通知渠道自动装配测试。
 *
 * @author Michael
 * @since 1.0.0
 */
class ChaosNotificationAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class,
                    ChaosNotificationAutoConfiguration.class));

    @Test
    void shouldRegisterWebhookOnlyWithoutSmtp() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(NotificationService.class);
            assertThat(context).hasSingleBean(WebhookNotificationChannel.class);
            assertThat(context).doesNotHaveBean(MailNotificationChannel.class);
            assertThat(context.getBean(NotificationService.class).supports("mail")).isFalse();
        });
    }

    @Test
    void shouldRegisterMailChannelWhenSmtpConfigured() {
        contextRunner.withPropertyValues("spring.mail.host=smtp.example.com",
                        "chaos.service.notify.mail-from=noreply@example.com",
                        "chaos.service.notify.webhook-endpoints.ops.url=https://hooks.example.com/ops",
                        "chaos.service.notify.webhook-endpoints.ops.secret=s3cr3t")
                .run(context -> {
                    NotificationService notificationService = context.getBean(NotificationService.class);
                    assertThat(notificationService.supports("mail")).isTrue();
                    assertThat(notificationService.supports("webhook")).isTrue();
                });
    }

    @Test
    void incompleteWebhookEndpointShouldFailWithDiagnostic() {
        contextRunner.withPropertyValues("chaos.service.notify.webhook-endpoints.ops.url=https://hooks.example.com/ops")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("webhook-endpoints.ops"));
    }

    @Test
    void shouldRegisterPushChannelWhenPushRelayPresentAndSupportRetry() {
        LocalPushRelay relay = new LocalPushRelay();
        List<String> events = new ArrayList<>();
        relay.subscribe(msg -> events.add(msg.event()));

        contextRunner.withBean(PushRelay.class, () -> relay)
                .withPropertyValues(
                        "chaos.service.notify.retry-enabled=true",
                        "chaos.service.notify.max-attempts=2",
                        "chaos.service.notify.backoff-ms=0")
                .run(context -> {
                    assertThat(context).hasSingleBean(PushNotificationChannel.class);
                    NotificationService notificationService = context.getBean(NotificationService.class);
                    assertThat(notificationService.supports("push")).isTrue();
                    notificationService.send(new Notification("push", List.of("u-1"), "标题", "内容",
                            Map.of("tenantId", "t1", "event", "sys_notice")));
                    assertThat(events).containsExactly("sys_notice");
                });
    }

    /**
     * 异步并发与排队上限取自配置：并发 1、不排队时，第一条还在发送，第二条就被拒绝而不是无限起线程。
     */
    @Test
    void asyncLimitsShouldComeFromProperties() {
        java.util.concurrent.CountDownLatch sending = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        com.chaos.service.notify.NotificationChannel blocking = new com.chaos.service.notify.NotificationChannel() {
            @Override
            public String name() {
                return "sms";
            }

            @Override
            public void send(Notification notification) {
                sending.countDown();
                try {
                    if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
                        throw new IllegalStateException("release latch timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
            }
        };
        contextRunner.withBean("smsChannel", com.chaos.service.notify.NotificationChannel.class, () -> blocking)
                .withPropertyValues("chaos.service.notify.async-max-concurrency=1",
                        "chaos.service.notify.async-queue-capacity=0")
                .run(context -> {
                    NotificationService service = context.getBean(NotificationService.class);
                    Notification notification = new Notification("sms", List.of("138"), null, "c", Map.of());
                    java.util.concurrent.CompletableFuture<Void> first = service.sendAsync(notification);
                    assertThat(sending.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

                    java.util.concurrent.CompletableFuture<Void> second = service.sendAsync(notification);
                    assertThat(second).isCompletedExceptionally();
                    assertThat(second.handle((ignored, ex) -> ex).join())
                            .isInstanceOf(com.chaos.service.notify.NotificationRejectedException.class);

                    release.countDown();
                    first.get(5, java.util.concurrent.TimeUnit.SECONDS);
                });
    }
}
