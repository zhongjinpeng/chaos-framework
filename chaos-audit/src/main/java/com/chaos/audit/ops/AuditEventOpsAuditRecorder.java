package com.chaos.audit.ops;

import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;
import com.chaos.audit.AuditSupport;
import com.chaos.core.ops.OpsAuditEvent;
import com.chaos.core.ops.OpsAuditRecorder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 把运维端点的操作记录转成审计事件发布。
 *
 * <p>审计动作为 {@code ops.<端点 ID>.<操作>}，例如 {@code ops.chaosMqOutboxOps.purge}；被拒绝的操作结果为
 * {@link AuditOutcome#DENIED}。操作参数与结果写入审计属性。
 *
 * @author Michael
 * @since 4.4.0
 */
public class AuditEventOpsAuditRecorder implements OpsAuditRecorder {

    /**
     * 运维操作审计动作的前缀。
     */
    public static final String ACTION_PREFIX = "ops.";

    private final Supplier<AuditEventPublisher> publisher;

    /**
     * @param publisher 审计事件发布器
     */
    public AuditEventOpsAuditRecorder(AuditEventPublisher publisher) {
        Objects.requireNonNull(publisher, "publisher must not be null");
        this.publisher = () -> publisher;
    }

    private AuditEventOpsAuditRecorder(Supplier<AuditEventPublisher> publisher, boolean lazy) {
        this.publisher = Objects.requireNonNull(publisher, "publisher must not be null");
    }

    /**
     * 创建在每次记录时才获取发布器的实例，用于发布器 Bean 由其他自动配置提供、创建顺序不确定的场景。
     *
     * @param publisher 延迟获取的审计事件发布器；返回 {@code null} 时不发布
     * @return 审计出口
     */
    public static AuditEventOpsAuditRecorder lazy(Supplier<AuditEventPublisher> publisher) {
        return new AuditEventOpsAuditRecorder(publisher, true);
    }

    @Override
    public void record(OpsAuditEvent event) {
        AuditEventPublisher target = publisher.get();
        if (target == null) {
            return;
        }
        Map<String, String> attributes = new LinkedHashMap<>(event.details());
        attributes.put("endpoint", event.endpoint());
        AuditEvent.Builder builder = AuditSupport
                .event(ACTION_PREFIX + event.endpoint() + "." + event.action(),
                        event.accepted() ? AuditOutcome.SUCCESS : AuditOutcome.DENIED)
                .principalId(event.operator())
                .attributes(attributes);
        if (!event.tenantId().isEmpty()) {
            builder.tenantId(event.tenantId());
        }
        target.publish(builder.build());
    }
}
