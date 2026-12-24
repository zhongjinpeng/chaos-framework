package com.chaos.autoconfigure.service;

import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import com.chaos.core.exception.BizException;
import com.chaos.core.metrics.ChaosMetrics;
import com.chaos.core.push.PushRelay;
import com.chaos.service.notify.MailNotificationChannel;
import com.chaos.service.notify.NotificationChannel;
import com.chaos.service.notify.NotificationOutbox;
import com.chaos.service.notify.NotificationService;
import com.chaos.service.notify.PushNotificationChannel;
import com.chaos.service.notify.WebhookNotificationChannel;
import com.chaos.service.retry.RetryExecutor;
import com.chaos.service.retry.SpringRetryExecutor;
import org.springframework.beans.factory.annotation.Qualifier;
import tools.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.retry.support.RetryTemplateBuilder;
import org.springframework.util.ClassUtils;

/**
 * 通知渠道自动装配：存在 {@link JavaMailSender}（配置了 {@code spring.mail.host}）时注册邮件渠道，
 * 存在 {@link PushRelay} 时注册站内实时推送渠道（{@code push}），
 * Webhook 渠道使用 {@code chaos.service.notify.webhook-endpoints} 中的端点；业务注册的其他
 * {@link NotificationChannel} Bean（如短信）一并交给 {@link NotificationService}。
 *
 * @author Michael
 * @since 1.0.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.metrics.ChaosMetricsAutoConfiguration",
        "com.chaos.autoconfigure.web.ChaosWebAutoConfiguration",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration",
        "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration"
})
@ConditionalOnClass(name = {"com.chaos.service.notify.NotificationService", "tools.jackson.databind.ObjectMapper"})
@EnableConfigurationProperties(ChaosServiceProperties.class)
public class ChaosNotificationAutoConfiguration {

    private static final boolean SPRING_RETRY_PRESENT = ClassUtils.isPresent(
            "org.springframework.retry.support.RetryTemplate",
            ChaosNotificationAutoConfiguration.class.getClassLoader());

    /**
     * 注册 Webhook 渠道。没有配置端点时也注册：发送到未配置的端点会明确报错。
     */
    @Bean
    @ConditionalOnMissingBean(WebhookNotificationChannel.class)
    public WebhookNotificationChannel webhookNotificationChannel(ChaosServiceProperties properties,
            ObjectProvider<ObjectMapper> objectMapper, ObjectProvider<Clock> clock) {
        ChaosServiceProperties.Notify notify = properties.getNotify();
        Map<String, WebhookNotificationChannel.Endpoint> endpoints = new LinkedHashMap<>();
        notify.getWebhookEndpoints().forEach((name, endpoint) -> {
            if (endpoint.getUrl() == null || endpoint.getSecret() == null || endpoint.getSecret().isBlank()) {
                throw new ChaosDiagnosticException(ChaosDiagnostic.of(
                        "Webhook 端点 " + name + " 配置不完整",
                        "chaos.service.notify.webhook-endpoints." + name + " 缺少 url 或 secret",
                        "补充 url 与 secret（secret 通过环境变量注入，接收方用它校验签名）"));
            }
            endpoints.put(name, new WebhookNotificationChannel.Endpoint(endpoint.getUrl(), endpoint.getSecret()));
        });
        return new WebhookNotificationChannel(endpoints, objectMapper.getIfAvailable(ObjectMapper::new),
                notify.getWebhookTimeout(), clock.getIfAvailable(Clock::systemUTC));
    }

    /**
     * 注册通知服务，汇总全部渠道，并按配置接入可选重试、异步执行器与可靠发送。
     *
     * <p>异步发送优先使用 {@code applicationTaskExecutor}，其次是唯一（或 {@code @Primary}）的执行器；
     * 都没有时使用虚拟线程，不会占用 JVM 公共线程池。</p>
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationService notificationService(
            ObjectProvider<NotificationChannel> channels,
            ObjectProvider<ChaosMetrics> metrics,
            ChaosServiceProperties properties,
            ObjectProvider<RetryExecutor> fallbackRetryExecutor,
            ObjectProvider<TaskExecutor> taskExecutor,
            @Qualifier("applicationTaskExecutor") ObjectProvider<TaskExecutor> applicationTaskExecutor,
            ObjectProvider<NotificationOutbox> outbox) {
        ChaosServiceProperties.Notify notify = properties.getNotify();
        RetryExecutor retryExecutor = null;
        if (notify.isRetryEnabled()) {
            if (SPRING_RETRY_PRESENT) {
                retryExecutor = NotifyRetrySupport.create(notify.getMaxAttempts(), notify.getBackoffMs());
            } else {
                retryExecutor = fallbackRetryExecutor.getIfAvailable();
            }
        }
        return new NotificationService(
                channels.orderedStream().toList(),
                metrics.getIfAvailable(),
                retryExecutor,
                applicationTaskExecutor.getIfAvailable(taskExecutor::getIfUnique),
                outbox.getIfAvailable(),
                new NotificationService.AsyncLimits(
                        Math.max(1, notify.getAsyncMaxConcurrency()), Math.max(0, notify.getAsyncQueueCapacity())));
    }

    /**
     * 邮件渠道；只在 classpath 有 Spring 邮件支持且容器中有 {@link JavaMailSender} 时注册。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JavaMailSender.class, MailNotificationChannel.class})
    static class MailChannelConfiguration {

        @Bean
        @ConditionalOnBean(JavaMailSender.class)
        @ConditionalOnMissingBean(MailNotificationChannel.class)
        MailNotificationChannel mailNotificationChannel(JavaMailSender javaMailSender, ChaosServiceProperties properties) {
            return new MailNotificationChannel(javaMailSender, properties.getNotify().getMailFrom());
        }
    }

    /**
     * 站内实时推送渠道；容器存在 {@link PushRelay}（本地 SSE 或 Redis Pub/Sub）时自动注册。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({PushRelay.class, PushNotificationChannel.class})
    @ConditionalOnProperty(prefix = "chaos.service.notify", name = "push-enabled", havingValue = "true",
            matchIfMissing = true)
    static class PushChannelConfiguration {

        @Bean
        @ConditionalOnBean(PushRelay.class)
        @ConditionalOnMissingBean(PushNotificationChannel.class)
        PushNotificationChannel pushNotificationChannel(
                PushRelay pushRelay,
                ObjectProvider<ObjectMapper> objectMapper) {
            return new PushNotificationChannel(pushRelay, objectMapper.getIfAvailable(ObjectMapper::new));
        }
    }

    private static final class NotifyRetrySupport {

        private NotifyRetrySupport() {
        }

        static RetryExecutor create(int configuredMaxAttempts, long configuredBackoffMs) {
            int maxAttempts = Math.max(configuredMaxAttempts, 1);
            long backoffMs = Math.max(configuredBackoffMs, 0L);
            RetryTemplateBuilder builder = RetryTemplate.builder()
                    .maxAttempts(maxAttempts)
                    .notRetryOn(List.of(BizException.class, IllegalArgumentException.class))
                    .traversingCauses();
            RetryTemplate template = (backoffMs > 0 ? builder.fixedBackoff(backoffMs) : builder.noBackoff()).build();
            return new SpringRetryExecutor(template, maxAttempts, backoffMs);
        }
    }
}
