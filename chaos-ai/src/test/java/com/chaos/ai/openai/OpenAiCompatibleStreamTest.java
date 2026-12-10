package com.chaos.ai.openai;

import com.chaos.ai.testing.FakeModelServer;
import com.chaos.ai.testing.RecordingListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ToolCall;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class OpenAiCompatibleStreamTest {

    private FakeModelServer server;
    private OpenAiCompatibleChatModel model;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeModelServer();
        model = new OpenAiCompatibleChatModel(new OpenAiCompatibleOptions("qwen", server.baseUrl(), "k", Map.of(),
                "assistant", "qwen-max", ModelCapabilities.DEFAULT, null, Duration.ofSeconds(2),
                Duration.ofSeconds(5), Duration.ofMillis(400), 1024 * 1024, true, null));
    }

    @AfterEach
    void tearDown() {
        model.close();
        server.close();
    }

    @Test
    void shouldStreamDeltasAndAggregateResult() throws Exception {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                ": keep-alive",
                "data: {\"model\":\"qwen-max-latest\",\"choices\":[{\"delta\":{\"reasoning_content\":\"想\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"好\"},\"finish_reason\":\"stop\"}]}",
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":1}}}",
                "data: [DONE]"));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);
        ChatResponse response = handle.completion().get(5, TimeUnit.SECONDS);

        assertThat(listener.text).containsExactly("你", "好");
        assertThat(listener.reasoning).containsExactly("想");
        assertThat(response.text()).isEqualTo("你好");
        assertThat(response.reasoning()).isEqualTo("想");
        assertThat(response.finishReason()).isEqualTo(FinishReason.STOP);
        assertThat(response.modelId()).isEqualTo("qwen-max-latest");
        assertThat(response.usage().totalTokens()).isEqualTo(5);
        assertThat(response.usage().cacheReadTokens()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(2)).until(() -> listener.terminalCalls.get() == 1);
        assertThat(listener.completed).containsExactly(response);

        JsonNode body = OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body());
        assertThat(body.path("stream").asBoolean()).isTrue();
        assertThat(body.path("stream_options").path("include_usage").asBoolean()).isTrue();
    }

    @Test
    void shouldAssembleFragmentedToolCalls() throws Exception {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"city\\\":\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"北京\\\"}\"}},"
                        + "{\"index\":1,\"id\":\"call_b\",\"function\":{\"name\":\"get_time\",\"arguments\":\"{}\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                "data: [DONE]"));

        ChatResponse response = model.stream(ChatRequest.of("北京天气和时间"), new RecordingListener())
                .completion().get(5, TimeUnit.SECONDS);

        assertThat(response.finishReason()).isEqualTo(FinishReason.TOOL_CALLS);
        assertThat(response.toolCalls()).containsExactly(
                new ToolCall("call_a", "get_weather", "{\"city\":\"北京\"}"),
                new ToolCall("call_b", "get_time", "{}"));
    }

    @Test
    void shouldCompleteWhenStreamEndsAfterFinishReasonWithoutDone() throws Exception {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"length\"}]}"));

        ChatResponse response = model.stream(ChatRequest.of("hi"), new RecordingListener())
                .completion().get(5, TimeUnit.SECONDS);

        assertThat(response.finishReason()).isEqualTo(FinishReason.LENGTH);
    }

    @Test
    void shouldFailWhenStreamIsTruncated() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                "data: {\"choices\":[{\"delta\":{\"content\":\"半句\"}}]}"));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);

        assertFailure(handle, AiErrorCode.AI_UNAVAILABLE);
        await().atMost(Duration.ofSeconds(2)).until(() -> listener.terminalCalls.get() == 1);
        assertThat(listener.errors).hasSize(1);
        assertThat(listener.completed).isEmpty();
    }

    @Test
    void shouldReportHttpErrorsThroughListener() {
        server.respond(exchange -> FakeModelServer.json(exchange, 429, "{\"error\":{\"message\":\"busy\"}}"));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);

        assertFailure(handle, AiErrorCode.AI_RATE_LIMITED);
        await().atMost(Duration.ofSeconds(2)).until(() -> listener.terminalCalls.get() == 1);
        assertThat(listener.errors.getFirst().providerDetail()).contains("busy");
    }

    @Test
    void shouldReportJsonErrorReturnedInsteadOfStream() {
        server.respond(exchange -> FakeModelServer.json(exchange, 200,
                "{\"error\":{\"code\":\"data_inspection_failed\",\"message\":\"blocked\"}}"));

        assertFailure(model.stream(ChatRequest.of("hi"), new RecordingListener()), AiErrorCode.AI_CONTENT_FORBIDDEN);
    }

    @Test
    void shouldReportErrorEventInsideStream() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}",
                "data: {\"error\":{\"message\":\"overloaded\",\"code\":\"server_error\"}}"));

        assertFailure(model.stream(ChatRequest.of("hi"), new RecordingListener()), AiErrorCode.AI_PROVIDER_ERROR);
    }

    @Test
    void shouldTimeOutIdleStream() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 3_000,
                "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}",
                "data: [DONE]"));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);

        assertFailure(handle, AiErrorCode.AI_TIMEOUT);
        assertThat(listener.text).containsExactly("a");
    }

    @Test
    void shouldStopCallbacksAfterCancel() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 200,
                "data: {\"choices\":[{\"delta\":{\"content\":\"1\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"2\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"3\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"content\":\"4\"},\"finish_reason\":\"stop\"}]}",
                "data: [DONE]"));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);
        await().atMost(Duration.ofSeconds(2)).until(() -> !listener.text.isEmpty());
        handle.cancel();
        int received = listener.text.size();
        FakeModelServer.sleep(1_200);

        assertThat(listener.text).hasSize(received);
        assertThat(listener.terminalCalls.get()).isZero();
        assertThatThrownBy(() -> handle.completion().get(2, TimeUnit.SECONDS))
                .isInstanceOf(CancellationException.class);
    }

    @Test
    void shouldOmitStreamOptionsWhenDisabled() throws Exception {
        model.close();
        model = new OpenAiCompatibleChatModel(new OpenAiCompatibleOptions("ollama", server.baseUrl(), null, Map.of(),
                "local", "qwen3:8b", ModelCapabilities.DEFAULT, null, null, null, null, 1024, false, null));
        server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}", "data: [DONE]"));

        model.stream(ChatRequest.of("hi"), new RecordingListener()).completion().get(5, TimeUnit.SECONDS);

        assertThat(OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body()).has("stream_options")).isFalse();
    }

    private static void assertFailure(ChatStreamHandle handle, AiErrorCode code) {
        assertThatThrownBy(() -> handle.completion().get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(AiException.class)
                .satisfies(e -> assertThat(((AiException) e.getCause()).aiErrorCode()).isEqualTo(code));
    }
}
