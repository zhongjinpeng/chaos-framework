package com.chaos.ai.anthropic;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ProviderPayload;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;
import com.chaos.ai.testing.FakeModelServer;
import com.chaos.ai.testing.RecordingListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

class AnthropicChatModelTest {

    private static final ToolSpec ORDER_TOOL = new ToolSpec("get_order", "查询订单",
            "{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"}},\"required\":[\"id\"]}");

    private FakeModelServer server;
    private AnthropicChatModel model;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer();
        model = newModel(ModelCapabilities.DEFAULT, Duration.ofSeconds(30));
    }

    @AfterEach
    void tearDown() {
        model.close();
        server.close();
    }

    private AnthropicChatModel newModel(ModelCapabilities capabilities, Duration readTimeout) {
        return new AnthropicChatModel(new AnthropicOptions("claude", server.root(), "sk-ant-test",
                Map.of("X-Extra", "1"), "assistant", "claude-opus-5-5", capabilities, null,
                Duration.ofSeconds(2), readTimeout, Duration.ofSeconds(2)));
    }

    private static String event(String type, String json) {
        return "event: " + type + "\ndata: " + json;
    }

    private static String messageStart() {
        return event("message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\","
                + "\"role\":\"assistant\",\"model\":\"claude-opus-5-5\",\"content\":[],\"stop_reason\":null,"
                + "\"stop_sequence\":null,\"usage\":{\"input_tokens\":10,\"output_tokens\":1,"
                + "\"cache_read_input_tokens\":4,\"cache_creation_input_tokens\":2}}}");
    }

    private static String blockStart(int index, String block) {
        return event("content_block_start", "{\"type\":\"content_block_start\",\"index\":" + index
                + ",\"content_block\":" + block + "}");
    }

    private static String delta(int index, String delta) {
        return event("content_block_delta", "{\"type\":\"content_block_delta\",\"index\":" + index
                + ",\"delta\":" + delta + "}");
    }

    private static String blockStop(int index) {
        return event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":" + index + "}");
    }

    private static String messageDelta(String stopReason) {
        return event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"" + stopReason
                + "\",\"stop_sequence\":null},\"usage\":{\"output_tokens\":20}}");
    }

    private static String messageStop() {
        return event("message_stop", "{\"type\":\"message_stop\"}");
    }

    private static String[] toolUseTurn() {
        return new String[]{
                messageStart(),
                blockStart(0, "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}"),
                delta(0, "{\"type\":\"thinking_delta\",\"thinking\":\"先查订单\"}"),
                delta(0, "{\"type\":\"signature_delta\",\"signature\":\"sig-123\"}"),
                blockStop(0),
                blockStart(1, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(1, "{\"type\":\"text_delta\",\"text\":\"我来\"}"),
                delta(1, "{\"type\":\"text_delta\",\"text\":\"查一下\"}"),
                blockStop(1),
                blockStart(2, "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_order\",\"input\":{}}"),
                delta(2, "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"id\\\":\"}"),
                delta(2, "{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"1001\\\"}\"}"),
                blockStop(2),
                messageDelta("tool_use"),
                messageStop()
        };
    }

    @Test
    void streamShouldDeliverDeltasAndAccumulateToolCallsUsageAndPayload() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, toolUseTurn()));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.builder()
                .system("你是客服")
                .user("订单 1001 到哪了")
                .tool(ORDER_TOOL)
                .build(), listener);
        ChatResponse response = handle.completion().join();

        assertThat(listener.text).containsExactly("我来", "查一下");
        assertThat(listener.reasoning).containsExactly("先查订单");
        assertThat(listener.completed).containsExactly(response);
        assertThat(listener.terminalCalls).hasValue(1);
        assertThat(response.text()).isEqualTo("我来查一下");
        assertThat(response.reasoning()).isEqualTo("先查订单");
        assertThat(response.finishReason()).isEqualTo(FinishReason.TOOL_CALLS);
        assertThat(response.toolCalls()).singleElement().satisfies(call -> {
            assertThat(call.id()).isEqualTo("toolu_1");
            assertThat(call.name()).isEqualTo("get_order");
            assertThat(call.argumentsJson()).isEqualTo("{\"id\":\"1001\"}");
        });
        // input_tokens 不含缓存部分，这里加回去：10 + 4 + 2
        assertThat(response.usage().inputTokens()).isEqualTo(16);
        assertThat(response.usage().cacheReadTokens()).isEqualTo(4);
        assertThat(response.usage().outputTokens()).isEqualTo(20);
        assertThat(response.modelId()).isEqualTo("claude-opus-5-5");
        assertThat(response.providerPayload()).isNotNull();
        assertThat(response.providerPayload().format()).isEqualTo(AnthropicCodec.PAYLOAD_FORMAT);
        assertThat(response.providerPayload().data()).contains("sig-123");

        FakeModelServer.Recorded request = server.lastRequest();
        assertThat(request.path()).isEqualTo("/v1/messages");
        // 鉴权头由 SDK 决定（x-api-key 或 Authorization: Bearer）
        assertThat(request.apiKey() != null ? request.apiKey() : request.authorization()).contains("sk-ant-test");
        assertThat(request.extraHeader()).isEqualTo("1");
        assertThat(request.body())
                .contains("\"model\":\"claude-opus-5-5\"")
                .contains("\"max_tokens\":16000")
                .contains("\"stream\":true")
                .contains("\"system\":\"你是客服\"")
                .contains("\"name\":\"get_order\"")
                .contains("\"required\":[\"id\"]");
    }

    @Test
    void nextTurnShouldReplayThinkingBlocksAndGroupToolResults() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, toolUseTurn()));
        ChatRequest first = ChatRequest.builder().user("订单 1001 到哪了").tool(ORDER_TOOL).build();
        ChatResponse response = model.chat(first);

        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"已发货\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));
        ChatResponse second = model.chat(first.toBuilder()
                .message(response.toMessage())
                .message(ChatMessage.toolResult("toolu_1", "{\"status\":\"shipped\"}"))
                .build());

        assertThat(second.text()).isEqualTo("已发货");
        assertThat(second.finishReason()).isEqualTo(FinishReason.STOP);
        String body = server.lastRequest().body();
        assertThat(body)
                .contains("\"signature\":\"sig-123\"")
                .contains("\"type\":\"thinking\"")
                .contains("\"tool_use_id\":\"toolu_1\"")
                .contains("{\\\"status\\\":\\\"shipped\\\"}");
    }

    @Test
    void foreignPayloadShouldBeIgnoredAndGenericFieldsUsed() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"好的\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));
        ChatMessage foreign = ChatMessage.assistant(null,
                List.of(new ToolCall("call_9", "get_order", "{\"id\":\"7\"}")),
                new ProviderPayload("openai.other", "{}"));

        model.chat(ChatRequest.builder()
                .user("查订单 7")
                .message(foreign)
                .message(ChatMessage.toolResult("call_9", "ok"))
                .tool(ORDER_TOOL)
                .build());

        assertThat(server.lastRequest().body())
                .contains("\"type\":\"tool_use\"")
                .contains("\"id\":\"call_9\"")
                .contains("\"input\":{\"id\":\"7\"}");
    }

    @Test
    void chatShouldPassProviderOptionsAndRejectReservedKeys() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"ok\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));

        model.chat(ChatRequest.builder().user("hi").maxTokens(512)
                .providerOption("output_config", Map.of("effort", "low")).build());

        assertThat(server.lastRequest().body())
                .contains("\"max_tokens\":512")
                .contains("\"output_config\":{\"effort\":\"low\"}");
        assertThatThrownBy(() -> model.chat(ChatRequest.builder().user("hi").providerOption("model", "x").build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusalShouldMapToContentFilter() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                messageDelta("refusal"), messageStop()));

        assertThat(model.chat(ChatRequest.of("hi")).finishReason()).isEqualTo(FinishReason.CONTENT_FILTER);
    }

    @Test
    void httpErrorsShouldMapToAiErrorCodes() {
        server.respond(exchange -> FakeModelServer.json(exchange, 429,
                "{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"slow down\"}}"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_RATE_LIMITED);
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.httpStatus()).isEqualTo(429);
                    assertThat(e.providerDetail()).contains("slow down");
                    assertThat(e.getMessage()).doesNotContain("slow down");
                });

        server.respond(exchange -> FakeModelServer.json(exchange, 529,
                "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_UNAVAILABLE));

        server.respond(exchange -> FakeModelServer.json(exchange, 401,
                "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"bad key\"}}"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR);
                    assertThat(e.retryable()).isFalse();
                });
    }

    @Test
    void errorEventInsideStreamShouldMapByErrorType() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                event("error", "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"x\"}}")));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);

        await().atMost(5, TimeUnit.SECONDS).until(() -> handle.completion().isDone());
        assertThat(listener.errors).singleElement()
                .satisfies(e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_UNAVAILABLE));
        assertThat(listener.terminalCalls).hasValue(1);
    }

    @Test
    void truncatedStreamShouldFailAsUnavailable() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"半句\"}")));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_UNAVAILABLE);
                    assertThat(e.retryable()).isTrue();
                });
    }

    @Test
    void chatShouldTimeOutWhenResponseNeverCompletes() {
        AnthropicChatModel slow = newModel(ModelCapabilities.DEFAULT, Duration.ofMillis(300));
        server.respond(exchange -> FakeModelServer.sse(exchange, 200, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"a\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"b\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"c\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));
        try {
            assertThatThrownBy(() -> slow.chat(ChatRequest.of("hi")))
                    .isInstanceOfSatisfying(AiException.class,
                            e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_TIMEOUT));
        } finally {
            slow.close();
        }
    }

    @Test
    void cancelShouldStopCallbacks() {
        server.respond(exchange -> FakeModelServer.sse(exchange, 300, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"a\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"b\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"c\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));
        RecordingListener listener = new RecordingListener();

        ChatStreamHandle handle = model.stream(ChatRequest.of("hi"), listener);
        await().atMost(5, TimeUnit.SECONDS).until(() -> !listener.text.isEmpty());
        handle.cancel();

        assertThat(handle.completion()).isCancelled();
        FakeModelServer.sleep(1200);
        assertThat(listener.terminalCalls).hasValue(0);
        assertThat(listener.text).hasSizeLessThan(3);
    }

    @Test
    void capabilitiesShouldBeCheckedBeforeSending() {
        AnthropicChatModel limited = newModel(new ModelCapabilities(false, false, false, 0), Duration.ofSeconds(5));
        try {
            assertThatThrownBy(() -> limited.chat(ChatRequest.builder().user("hi").tool(ORDER_TOOL).build()))
                    .isInstanceOfSatisfying(AiException.class,
                            e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));
            assertThatThrownBy(() -> limited.stream(ChatRequest.of("hi"), new RecordingListener()))
                    .isInstanceOf(AiException.class);
            assertThatThrownBy(() -> limited.chat(ChatRequest.builder()
                    .user(List.of(ContentPart.imageData("image/png", "AQID"))).build()))
                    .isInstanceOfSatisfying(AiException.class,
                            e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));
            assertThat(server.requests()).isEmpty();
        } finally {
            limited.close();
        }
    }

    @Test
    void shouldEncodeMultimodalUserMessageAsContentBlocks() {
        AnthropicChatModel vision = newModel(new ModelCapabilities(true, true, true, 0), Duration.ofSeconds(30));
        server.respond(exchange -> FakeModelServer.sse(exchange, 0, messageStart(),
                blockStart(0, "{\"type\":\"text\",\"text\":\"\"}"),
                delta(0, "{\"type\":\"text_delta\",\"text\":\"收到\"}"),
                blockStop(0), messageDelta("end_turn"), messageStop()));
        try {
            ChatResponse response = vision.chat(ChatRequest.builder()
                    .user("分析图片", List.of(
                            ContentPart.imageData("image/png", "AQID"),
                            ContentPart.imageData("image/jpeg", "AQID"),
                            ContentPart.imageData("image/gif", "AQID"),
                            ContentPart.imageData("image/webp", "AQID"),
                            ContentPart.imageUrl("https://cdn.example.com/a.png", "high")))
                    .build());

            assertThat(response.text()).isEqualTo("收到");
            String body = server.lastRequest().body();
            assertThat(body)
                    .contains("{\"text\":\"分析图片\",\"type\":\"text\"}")
                    .contains("{\"source\":{\"data\":\"AQID\",\"media_type\":\"image/png\",\"type\":\"base64\"},\"type\":\"image\"}")
                    .contains("{\"source\":{\"data\":\"AQID\",\"media_type\":\"image/jpeg\",\"type\":\"base64\"},\"type\":\"image\"}")
                    .contains("{\"source\":{\"data\":\"AQID\",\"media_type\":\"image/gif\",\"type\":\"base64\"},\"type\":\"image\"}")
                    .contains("{\"source\":{\"data\":\"AQID\",\"media_type\":\"image/webp\",\"type\":\"base64\"},\"type\":\"image\"}")
                    .contains("{\"source\":{\"type\":\"url\",\"url\":\"https://cdn.example.com/a.png\"},\"type\":\"image\"}")
                    .doesNotContain("\"detail\"");
        } finally {
            vision.close();
        }
    }

    @Test
    void optionsShouldRequireApiKeyAndMaskItInToString() {
        assertThatThrownBy(() -> AnthropicOptions.of("claude", " ", "assistant", "claude-opus-5-5"))
                .isInstanceOf(IllegalArgumentException.class);
        AnthropicOptions options = AnthropicOptions.of("claude", "sk-ant-secret", "assistant", "claude-opus-5-5");
        assertThat(options.toString()).doesNotContain("sk-ant-secret");
        assertThat(options.defaultMaxTokens()).isEqualTo(AnthropicOptions.DEFAULT_MAX_TOKENS);
    }
}
