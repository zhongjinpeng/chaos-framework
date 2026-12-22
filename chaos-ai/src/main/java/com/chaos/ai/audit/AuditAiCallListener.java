package com.chaos.ai.audit;

import com.chaos.ai.support.AiCallEvent;
import com.chaos.ai.support.AiCallListener;
import com.chaos.audit.AuditAttributeKeys;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.audit.AuditOutcome;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 把模型调用写入审计（动作 {@value #ACTION}）：谁、在哪个租户、调用了哪个模型、用了多少 token、结果如何。
 * 不记录提示词与回复内容。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class AuditAiCallListener implements AiCallListener {

    /** 审计动作。 */
    public static final String ACTION = "ai.chat";

    private final AuditEventPublisher publisher;

    public AuditAiCallListener(AuditEventPublisher publisher) {
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    @Override
    public void onCall(AiCallEvent event) {
        boolean failed = event.outcome() == AiCallEvent.Outcome.FAILURE;
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("model", event.model());
        attributes.put("provider", event.provider());
        attributes.put("modelId", event.modelId());
        attributes.put("stream", Boolean.toString(event.stream()));
        attributes.put("result", event.outcome().name().toLowerCase(Locale.ROOT));
        if (event.finishReason() != null) {
            attributes.put("finishReason", event.finishReason().name());
        }
        attributes.put("inputTokens", Long.toString(event.usage().inputTokens()));
        attributes.put("outputTokens", Long.toString(event.usage().outputTokens()));
        if (event.cost() != null) {
            attributes.put("cost", event.cost().amount().toPlainString());
            attributes.put("currency", event.cost().currency());
        }
        if (event.promptRef() != null) {
            attributes.put("prompt", event.promptRef());
        }
        attributes.put(AuditAttributeKeys.DURATION_MS, Long.toString(event.duration().toMillis()));
        if (failed && event.errorCode() != null) {
            attributes.put(AuditAttributeKeys.ERROR_TYPE, event.errorCode().code());
        }
        publisher.publish(AuditEvent.builder(ACTION, failed ? AuditOutcome.FAILURE : AuditOutcome.SUCCESS)
                .principalId(event.userId())
                .tenantId(event.tenantId())
                .traceId(event.traceId())
                .reason(failed && event.errorCode() != null ? event.errorCode().code() : null)
                .occurredAt(event.occurredAt())
                .attributes(attributes)
                .build());
    }
}
