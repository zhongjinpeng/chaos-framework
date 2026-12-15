package com.chaos.ai.support;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.FinishReason;
import com.chaos.ai.audit.AuditAiCallListener;
import com.chaos.ai.micrometer.MicrometerAiCallListener;
import com.chaos.ai.testing.RecordingListener;
import com.chaos.ai.testing.StubChatModel;
import com.chaos.audit.AuditEvent;
import com.chaos.audit.AuditOutcome;
import com.chaos.core.context.RequestContext;
import com.chaos.core.metrics.ChaosMeterNames;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ObservedChatModelTest {

    private final List<AiCallEvent> events = new CopyOnWriteArrayList<>();

    @AfterEach
    void clearContext() {
        RequestContext.clear();
    }

    @Test
    void successfulCallShouldPublishUsageAndContext() {
        RequestContext.setTenantId("t1");
        RequestContext.setUserId("u1");
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("hi"), List.of(events::add));

        model.chat(ChatRequest.of("hello"));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.model()).isEqualTo("m");
            assertThat(event.provider()).isEqualTo("m-provider");
            assertThat(event.outcome()).isEqualTo(AiCallEvent.Outcome.SUCCESS);
            assertThat(event.finishReason()).isEqualTo(FinishReason.STOP);
            assertThat(event.usage().totalTokens()).isEqualTo(15);
            assertThat(event.tenantId()).isEqualTo("t1");
            assertThat(event.userId()).isEqualTo("u1");
            assertThat(event.stream()).isFalse();
        });
    }

    @Test
    void failedCallShouldPublishErrorCodeAndRethrow() {
        AiException error = new AiException(AiErrorCode.AI_TIMEOUT, "p", "slow");
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenFail(error, null),
                List.of(events::add));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hello"))).isSameAs(error);
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.outcome()).isEqualTo(AiCallEvent.Outcome.FAILURE);
            assertThat(event.errorCode()).isEqualTo(AiErrorCode.AI_TIMEOUT);
        });
    }

    @Test
    void streamOutcomesShouldIncludeCancellation() {
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("ab").thenHang(),
                List.of(events::add));

        model.stream(ChatRequest.of("1"), new RecordingListener()).completion().join();
        ChatStreamHandle hanging = model.stream(ChatRequest.of("2"), new RecordingListener());
        hanging.cancel();

        assertThat(events).extracting(AiCallEvent::outcome)
                .containsExactly(AiCallEvent.Outcome.SUCCESS, AiCallEvent.Outcome.CANCELLED);
        assertThat(events).allMatch(AiCallEvent::stream);
    }

    @Test
    void failingListenerShouldNotBreakTheCall() {
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("hi"),
                List.of(event -> {
                    throw new IllegalStateException("boom");
                }, events::add));

        assertThat(model.chat(ChatRequest.of("hello")).text()).isEqualTo("hi");
        assertThat(events).hasSize(1);
    }

    @Test
    void micrometerListenerShouldRecordCallsDurationAndTokens() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("hi")
                .thenFail(new AiException(AiErrorCode.AI_RATE_LIMITED, "p", "busy"), null),
                List.of(new MicrometerAiCallListener(registry)));

        model.chat(ChatRequest.of("1"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("2"))).isInstanceOf(AiException.class);

        assertThat(registry.get(ChaosMeterNames.AI_CALLS).tags("outcome", "success", "error", "none").counter()
                .count()).isEqualTo(1);
        assertThat(registry.get(ChaosMeterNames.AI_CALLS).tags("outcome", "failure", "error", "AI_RATE_LIMITED")
                .counter().count()).isEqualTo(1);
        assertThat(registry.get(ChaosMeterNames.AI_TOKENS).tags("model", "m", "type", "input").counter().count())
                .isEqualTo(10);
        assertThat(registry.get(ChaosMeterNames.AI_TOKENS).tags("type", "output").counter().count()).isEqualTo(5);
        assertThat(registry.find(ChaosMeterNames.AI_TOKENS).tags("type", "cache_read").counter()).isNull();
        assertThat(registry.get(ChaosMeterNames.AI_CALL_DURATION).timers()).hasSize(2);
    }

    @Test
    void auditListenerShouldPublishWithoutContent() {
        List<AuditEvent> audits = new CopyOnWriteArrayList<>();
        RequestContext.setUserId("u1");
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("secret answer")
                .thenFail(new AiException(AiErrorCode.AI_CONTENT_FORBIDDEN, "p", "blocked"), null),
                List.of(new AuditAiCallListener(audits::add)));

        model.chat(ChatRequest.of("secret question"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("x"))).isInstanceOf(AiException.class);

        assertThat(audits).hasSize(2);
        AuditEvent ok = audits.get(0);
        assertThat(ok.action()).isEqualTo(AuditAiCallListener.ACTION);
        assertThat(ok.outcome()).isEqualTo(AuditOutcome.SUCCESS);
        assertThat(ok.principalId()).isEqualTo("u1");
        assertThat(ok.attributes()).containsEntry("model", "m").containsEntry("inputTokens", "10");
        assertThat(ok.attributes().values()).noneMatch(value -> value.contains("secret"));
        AuditEvent failed = audits.get(1);
        assertThat(failed.outcome()).isEqualTo(AuditOutcome.FAILURE);
        assertThat(failed.reason()).isEqualTo("AI_CONTENT_FORBIDDEN");
    }
}
