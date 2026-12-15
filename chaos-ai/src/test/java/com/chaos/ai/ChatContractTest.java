package com.chaos.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.core.exception.ErrorCodeConventions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ChatContractTest {

    @Test
    void shouldValidateMessages() {
        assertThatThrownBy(() -> ChatMessage.user(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChatMessage.assistant(null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChatMessage.toolResult(null, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChatMessage(ChatMessage.Role.USER, "x",
                List.of(new ToolCall("1", "t", "{}")), null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(ChatMessage.assistant(null, List.of(new ToolCall("1", "t", null))).toolCalls().getFirst()
                .argumentsJson()).isEqualTo("{}");
    }

    @Test
    void shouldValidateRequests() {
        assertThatThrownBy(() -> ChatRequest.builder().build()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChatRequest.builder().assistant("hi").user("x").build())
                .hasMessageContaining("first message");
        assertThatThrownBy(() -> ChatRequest.builder().user("x").maxTokens(0).build())
                .isInstanceOf(IllegalArgumentException.class);
        ToolSpec tool = new ToolSpec("t", "d", "{}");
        assertThatThrownBy(() -> ChatRequest.builder().user("x").tool(tool).tool(tool).build())
                .hasMessageContaining("unique");
        assertThatThrownBy(() -> new ToolSpec("bad name", "d", "{}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ToolSpec("t", " ", "{}")).isInstanceOf(IllegalArgumentException.class);

        ChatRequest request = ChatRequest.builder().system("s").user("x").maxTokens(10).tool(tool)
                .providerOption("temperature", 0.1).build();
        ChatRequest copy = request.toBuilder().assistant("y").user("z").build();
        assertThat(copy.messages()).hasSize(3);
        assertThat(copy.system()).isEqualTo("s");
        assertThat(copy.tools()).containsExactly(tool);
        assertThat(copy.providerOptions()).isEqualTo(Map.of("temperature", 0.1));
        assertThat(request.messages()).hasSize(1);
    }

    @Test
    void shouldConvertResponseToMessage() {
        ChatResponse response = new ChatResponse(null, null, List.of(new ToolCall("1", "t", "{}")),
                FinishReason.TOOL_CALLS, null, "m");

        assertThat(response.hasToolCalls()).isTrue();
        assertThat(response.toMessage().content()).isNull();
        assertThat(response.usage()).isEqualTo(TokenUsage.EMPTY);
        assertThat(new ChatResponse("hi", "", null, null, null, "m").toMessage().content()).isEqualTo("hi");
    }

    @Test
    void shouldResolveModelsByName() {
        ChatModel first = new StubModel("a");
        ChatModel second = new StubModel("b");

        ChatModels single = new ChatModels(Map.of("a", first), null);
        assertThat(single.getDefault()).isSameAs(first);

        ChatModels models = new ChatModels(Map.of("a", first, "b", second), "b");
        assertThat(models.getDefault()).isSameAs(second);
        assertThat(models.find("x")).isEmpty();
        assertThatThrownBy(() -> models.get("x")).hasMessageContaining("available");
        assertThatThrownBy(() -> new ChatModels(Map.of("a", first, "b", second), null).getDefault())
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ChatModels(Map.of("a", first), "z")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void errorCodesShouldFollowHttpConventions() {
        assertThat(ErrorCodeConventions.httpStatus(AiErrorCode.AI_RATE_LIMITED.code(), false)).isEqualTo(429);
        assertThat(ErrorCodeConventions.httpStatus(AiErrorCode.AI_TIMEOUT.code(), false)).isEqualTo(503);
        assertThat(ErrorCodeConventions.httpStatus(AiErrorCode.AI_UNAVAILABLE.code(), false)).isEqualTo(503);
        assertThat(ErrorCodeConventions.httpStatus(AiErrorCode.AI_CONTENT_FORBIDDEN.code(), false)).isEqualTo(403);
        assertThat(ErrorCodeConventions.httpStatus(AiErrorCode.AI_PROVIDER_ERROR.code(), false)).isEqualTo(500);
    }

    @Test
    void exceptionShouldKeepProviderDetailOutOfMessage() {
        AiException error = new AiException(AiErrorCode.AI_PROVIDER_ERROR, "p", 400, "x".repeat(600), null);

        assertThat(error.getMessage()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR.message());
        assertThat(error.providerDetail()).hasSize(503);
        assertThat(error.toString()).contains("provider=p").contains("status=400");
    }

    @Test
    void closeShouldCloseEveryCloseableModelAndReportFailures() {
        List<String> closed = new ArrayList<>();
        ChatModel ok = new CloseableStub("ok", closed, false);
        ChatModel broken = new CloseableStub("broken", closed, true);
        Map<String, ChatModel> map = new LinkedHashMap<>();
        map.put("ok", ok);
        map.put("broken", broken);
        map.put("plain", new StubModel("plain"));
        ChatModels models = new ChatModels(map, null);

        assertThatThrownBy(models::close).hasMessageContaining("broken");
        assertThat(closed).containsExactlyInAnyOrder("ok", "broken");
    }

    private static final class CloseableStub implements ChatModel, AutoCloseable {

        private final StubModel delegate;
        private final List<String> closed;
        private final boolean fail;

        CloseableStub(String name, List<String> closed, boolean fail) {
            this.delegate = new StubModel(name);
            this.closed = closed;
            this.fail = fail;
        }

        @Override
        public ModelInfo info() {
            return delegate.info();
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            return delegate.chat(request);
        }

        @Override
        public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
            return delegate.stream(request, listener);
        }

        @Override
        public void close() throws Exception {
            closed.add(delegate.name());
            if (fail) {
                throw new Exception("close failed");
            }
        }
    }

    private record StubModel(String name) implements ChatModel {

        @Override
        public ModelInfo info() {
            return new ModelInfo(name, "p", name, ModelCapabilities.DEFAULT);
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}
