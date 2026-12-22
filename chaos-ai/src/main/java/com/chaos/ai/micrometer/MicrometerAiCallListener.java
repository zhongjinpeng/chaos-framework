package com.chaos.ai.micrometer;

import com.chaos.ai.TokenUsage;
import com.chaos.ai.support.AiCallEvent;
import com.chaos.ai.support.AiCallListener;
import com.chaos.core.metrics.ChaosMeterNames;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Locale;
import java.util.Objects;

/**
 * 把模型调用记录为 Micrometer 指标：{@link ChaosMeterNames#AI_CALLS}、{@link ChaosMeterNames#AI_CALL_DURATION}、
 * {@link ChaosMeterNames#AI_TOKENS}，配置了单价时还有 {@link ChaosMeterNames#AI_COST}。
 * 标签只用配置中的逻辑名称、厂商名称和提示词版本，基数可控；按租户、用户统计请用审计记录。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class MicrometerAiCallListener implements AiCallListener {

    private final MeterRegistry registry;

    public MicrometerAiCallListener(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public void onCall(AiCallEvent event) {
        String outcome = event.outcome().name().toLowerCase(Locale.ROOT);
        registry.counter(ChaosMeterNames.AI_CALLS,
                "model", event.model(),
                "provider", event.provider(),
                ChaosMeterNames.TAG_OUTCOME, outcome,
                "error", event.errorCode() == null ? "none" : event.errorCode().code()).increment();
        registry.timer(ChaosMeterNames.AI_CALL_DURATION,
                "model", event.model(),
                "provider", event.provider(),
                ChaosMeterNames.TAG_OUTCOME, outcome).record(event.duration());
        TokenUsage usage = event.usage();
        tokens(event, "input", usage.inputTokens());
        tokens(event, "output", usage.outputTokens());
        tokens(event, "cache_read", usage.cacheReadTokens());
        if (event.cost() != null) {
            registry.counter(ChaosMeterNames.AI_COST,
                    "model", event.model(),
                    "provider", event.provider(),
                    "currency", event.cost().currency(),
                    "prompt", event.promptRef() == null ? "none" : event.promptRef())
                    .increment(event.cost().amount().doubleValue());
        }
    }

    private void tokens(AiCallEvent event, String type, long amount) {
        if (amount > 0) {
            registry.counter(ChaosMeterNames.AI_TOKENS,
                    "model", event.model(),
                    "provider", event.provider(),
                    "type", type).increment(amount);
        }
    }
}
