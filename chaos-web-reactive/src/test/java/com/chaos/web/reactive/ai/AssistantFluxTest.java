package com.chaos.web.reactive.ai;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ModelInfo;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.assistant.AssistantListener;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.AssistantStream;
import com.chaos.ai.assistant.ChatAssistant;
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
            listener.onReasoning("先想");
            listener.onToolCall(new ToolCall("c1", "order", "{}"));
            listener.onText("你好");
            listener.onComplete(new AssistantReply("你好", FinishReason.STOP, TokenUsage.EMPTY, List.of()));
            return new FakeStream();
        }).contextWrite(ctx -> ctx.put(RequestContextSnapshot.class,
                new RequestContextSnapshot("", "", "t1", "u1", "")));

        StepVerifier.create(flux.map(ServerSentEvent::event))
                .expectNext("reasoning", "tool", "text", "done")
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

    @Test
    void multimodalStreamOverloadsShouldForwardPartsAndReasoning() {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        ChatModel stub = new ChatModel() {
            @Override
            public ModelInfo info() {
                return new ModelInfo("vl", "p", "m", new ModelCapabilities(true, true, true, 0));
            }

            @Override
            public ChatResponse chat(ChatRequest request) {
                throw new UnsupportedOperationException();
            }

            @Override
            public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
                captured.set(request);
                ChatResponse reply = new ChatResponse("ok", "思", List.of(), FinishReason.STOP, TokenUsage.EMPTY, "m");
                listener.onReasoning("思");
                listener.onText("ok");
                listener.onComplete(reply);
                return new ChatStreamHandle() {
                    @Override
                    public void cancel() {
                    }

                    @Override
                    public CompletableFuture<ChatResponse> completion() {
                        return CompletableFuture.completedFuture(reply);
                    }
                };
            }
        };
        ChatAssistant assistant = ChatAssistant.builder(stub).name("test").build();
        ContentPart.ImageDataPart image = ContentPart.imageData("image/png", "AQID");

        StepVerifier.create(AssistantFlux.stream(assistant, "s1", "识图", List.of(image)).map(ServerSentEvent::event))
                .expectNext("reasoning", "text", "done")
                .verifyComplete();
        assertThat(captured.get().messages().getFirst().parts())
                .containsExactly(ContentPart.text("识图"), image);

        StepVerifier.create(AssistantFlux.stream(assistant, "s2", List.of(image)).map(ServerSentEvent::event))
                .expectNext("reasoning", "text", "done")
                .verifyComplete();
        assertThat(captured.get().messages().getFirst().parts()).containsExactly(image);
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
