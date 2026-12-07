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
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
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
}
