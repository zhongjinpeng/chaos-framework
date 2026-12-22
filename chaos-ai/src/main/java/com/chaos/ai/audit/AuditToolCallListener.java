package com.chaos.ai.audit;

import com.chaos.ai.support.ToolCallEvent;
import com.chaos.ai.support.ToolCallListener;
import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 把外部 AI 客户端的工具调用写入审计（动作 {@value #ACTION}），不记录参数与结果。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class AuditToolCallListener implements ToolCallListener {

    /** 审计动作。 */
    public static final String ACTION = "ai.tool";

    private final AuditEventPublisher publisher;

    public AuditToolCallListener(AuditEventPublisher publisher) {
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    @Override
    public void onToolCall(ToolCallEvent event) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("tool", event.tool());
        attributes.put("channel", event.channel());
        attributes.put("result", event.outcome().name().toLowerCase(Locale.ROOT));
        attributes.put(AuditAttributeKeys.DURATION_MS, Long.toString(event.duration().toMillis()));
        publisher.publish(AuditEvent.builder(ACTION, event.outcome() == ToolCallEvent.Outcome.FAILURE
                        ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS)
                .principalId(event.userId())
                .tenantId(event.tenantId())
                .traceId(event.traceId())
                .occurredAt(event.occurredAt())
                .attributes(attributes)
                .build());
    }
}
