package com.chaos.web.reactive.ai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.assistant.AssistantListener;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.AssistantStream;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class AssistantFluxTest {

    @Test
    void shouldEmitEventsWithReactorContextUser() {
        AtomicReference<String> user = new AtomicReference<>();
        var flux = AssistantFlux.events(listener -> {
            user.set(RequestContext.userId());
            listener.onToolCall(new ToolCall("c1", "order", "{}"));
            listener.onText("你好");
            listener.onComplete(new AssistantReply("你好", FinishReason.STOP, TokenUsage.EMPTY, List.of()));
            return new FakeStream();
        }).contextWrite(ctx -> ctx.put(RequestContextSnapshot.class,
                new RequestContextSnapshot("", "", "t1", "u1", "")));

        StepVerifier.create(flux.map(ServerSentEvent::event))
                .expectNext("tool", "text", "done")
                .verifyComplete();
        assertThat(user.get()).isEqualTo("u1");
        assertThat(RequestContext.current()).isEmpty();
    }

    @Test
    void errorsShouldBecomeErrorEvents() {
        var flux = AssistantFlux.events(listener -> {
            listener.onError(new AiException(AiErrorCode.AI_UNAVAILABLE, "p", "down"));
            return new FakeStream();
        });

        StepVerifier.create(flux)
                .assertNext(event -> {
                    assertThat(event.event()).isEqualTo("error");
                    assertThat(((Map<?, ?>) event.data()).get("code")).isEqualTo("AI_UNAVAILABLE");
                })
                .verifyComplete();
    }

    @Test
    void cancellingSubscriptionShouldCancelAssistant() {
        FakeStream stream = new FakeStream();
        AtomicReference<AssistantListener> listener = new AtomicReference<>();
        var flux = AssistantFlux.events(l -> {
            listener.set(l);
            return stream;
        });

        StepVerifier.create(flux).then(() -> listener.get().onText("a")).expectNextCount(1).thenCancel().verify();
        assertThat(stream.cancelled).isTrue();
    }

    private static final class FakeStream implements AssistantStream {
        private volatile boolean cancelled;

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public CompletableFuture<AssistantReply> completion() {
            return new CompletableFuture<>();
        }
    }
}
