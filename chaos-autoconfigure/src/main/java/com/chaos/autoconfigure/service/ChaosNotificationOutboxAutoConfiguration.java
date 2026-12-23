package com.chaos.autoconfigure.service;

import com.chaos.core.constant.ChaosHeaders;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.mq.MessageEnvelope;
import com.chaos.mq.MessagePublishException;
import com.chaos.mq.reliable.OutboxMessageRepository;
import com.chaos.mq.reliable.OutboxMessageRoute;
import com.chaos.mq.reliable.OutboxPublisher;
import com.chaos.service.notify.Notification;
import com.chaos.service.notify.NotificationOutbox;
import com.chaos.service.notify.NotificationService;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * 可靠通知装配：通知写入 outbox，提交后由派发器在本进程内交给 {@link NotificationService} 发送。
 *
 * <p>默认关闭。没有接入 Kafka、RocketMQ 的应用开启后，派发器会随之启动，outbox 中其他主题的消息因为没有
 * 发布器会重试并进入死信，因此不要与只写不发的集成事件混用。</p>
 *
 * @author Michael
 * @since 4.4.0
 */
@AutoConfiguration(
        afterName = "com.chaos.autoconfigure.mq.ChaosMqAutoConfiguration",
        beforeName = "com.chaos.autoconfigure.mq.ChaosMqOutboxAutoConfiguration")
@ConditionalOnClass(name = {
        "com.chaos.service.notify.NotificationService",
        "com.chaos.mq.reliable.OutboxMessageRoute",
        "tools.jackson.databind.ObjectMapper"
})
@ConditionalOnProperty(prefix = "chaos.service.notify", name = "outbox-enabled", havingValue = "true")
public class ChaosNotificationOutboxAutoConfiguration {

    /**
     * 通知在 outbox 中的主题。
     */
    static final String TOPIC = "chaos.notification";

    /**
     * 把通知保存到 outbox。写入端在使用时才获取，因为它由后续的 outbox 装配注册。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @ConditionalOnMissingBean
    public NotificationOutbox chaosNotificationOutbox(ObjectProvider<OutboxPublisher> outboxPublisher) {
        return notification -> outboxPublisher.getObject().publish(new MessageEnvelope<>(
                UUID.randomUUID().toString(), TOPIC, notification.channel(), notification, Map.of(), Instant.now())
                .withTraceHeaders());
    }

    /**
     * 派发时在本进程内发送通知，并恢复保存时的租户。
     */
    @Bean
    @ConditionalOnBean(OutboxMessageRepository.class)
    @ConditionalOnMissingBean(name = "chaosNotificationOutboxRoute")
    public OutboxMessageRoute chaosNotificationOutboxRoute(ObjectProvider<NotificationService> notificationService) {
        return new NotificationRoute(notificationService);
    }

    private record NotificationRoute(ObjectProvider<NotificationService> notificationService)
            implements OutboxMessageRoute {

        @Override
        public boolean supports(MessageEnvelope<?> message) {
            return TOPIC.equals(message.topic());
        }

        @Override
        public void deliver(MessageEnvelope<?> message) {
            if (!(message.payload() instanceof Notification notification)) {
                throw new MessagePublishException("outbox payload is not a notification: " + message.messageId());
            }
            Optional<RequestContextSnapshot> previous = RequestContext.current();
            RequestContext.clear();
            RequestContext.setTenantId(message.headers().get(ChaosHeaders.TENANT_ID));
            try {
                notificationService.getObject().send(notification);
            } finally {
                RequestContext.clear();
                previous.ifPresent(RequestContext::set);
            }
        }
    }
}
