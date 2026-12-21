package com.chaos.ai.openai;

import com.chaos.ai.testing.FakeModelServer;
import com.chaos.ai.testing.RecordingListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class OpenAiCompatibleChatModelTest {

    private static final ToolSpec WEATHER = new ToolSpec("get_weather", "查询城市天气",
            "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}},\"required\":[\"city\"]}");

    private FakeModelServer server;
    private OpenAiCompatibleChatModel model;

    @BeforeEach
    void setUp() throws Exception {
        server = new FakeModelServer();
        model = new OpenAiCompatibleChatModel(options(ModelCapabilities.DEFAULT, Duration.ofSeconds(5), 1024 * 1024));
    }

    @AfterEach
    void tearDown() {
        model.close();
        server.close();
    }

    private OpenAiCompatibleOptions options(ModelCapabilities capabilities, Duration readTimeout, long maxBytes) {
        return new OpenAiCompatibleOptions("deepseek", server.baseUrl(), "sk-test", Map.of("X-Extra", "1"),
                "assistant", "deepseek-chat", capabilities, 512, Duration.ofSeconds(2), readTimeout,
                Duration.ofSeconds(5), maxBytes, true, null);
    }

    @Test
    void shouldEncodeRequestAndDecodeResponse() {
        server.respond(exchange -> FakeModelServer.json(exchange, 200, """
                {"id":"x","model":"deepseek-chat-v3","choices":[{"index":0,"finish_reason":"stop",
                 "message":{"role":"assistant","content":"你好","reasoning_content":"先想一想"}}],
                 "usage":{"prompt_tokens":12,"completion_tokens":5,"prompt_cache_hit_tokens":8}}
                """));

        ChatResponse response = model.chat(ChatRequest.builder()
                .system("你是助手")
                .user("hi")
                .providerOption("temperature", 0.2)
                .build());

        assertThat(response.text()).isEqualTo("你好");
        assertThat(response.reasoning()).isEqualTo("先想一想");
        assertThat(response.finishReason()).isEqualTo(FinishReason.STOP);
        assertThat(response.modelId()).isEqualTo("deepseek-chat-v3");
        assertThat(response.usage().inputTokens()).isEqualTo(12);
        assertThat(response.usage().outputTokens()).isEqualTo(5);
        assertThat(response.usage().cacheReadTokens()).isEqualTo(8);

        FakeModelServer.Recorded request = server.lastRequest();
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.authorization()).isEqualTo("Bearer sk-test");
        assertThat(request.extraHeader()).isEqualTo("1");
        JsonNode body = OpenAiCompatibleCodec.mapper().readTree(request.body());
        assertThat(body.path("model").asString()).isEqualTo("deepseek-chat");
        assertThat(body.path("max_tokens").asInt()).isEqualTo(512);
        assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
        assertThat(body.has("stream")).isFalse();
        assertThat(body.path("messages").get(0).path("role").asString()).isEqualTo("system");
        assertThat(body.path("messages").get(1).path("content").isString()).isTrue();
        assertThat(body.path("messages").get(1).path("content").asString()).isEqualTo("hi");
    }

    @Test
    void shouldEncodeMultimodalUserMessageWhenVisionEnabled() {
        model.close();
        model = new OpenAiCompatibleChatModel(options(new ModelCapabilities(true, true, true, 8192),
                Duration.ofSeconds(5), 1024 * 1024));
        server.respond(exchange -> FakeModelServer.json(exchange, 200,
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"一只猫\"}}]}"));

        ChatResponse response = model.chat(ChatRequest.builder()
                .user("图里有什么", List.of(
                        ContentPart.imageData("image/png", "AQID"),
                        ContentPart.imageUrl("https://cdn.example.com/cat.jpg", "high"),
                        ContentPart.imageUrl("https://cdn.example.com/dog.jpg")))
                .build());

        assertThat(response.text()).isEqualTo("一只猫");
        JsonNode content = OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body())
                .path("messages").get(0).path("content");
        assertThat(content.isArray()).isTrue();
        assertThat(content).hasSize(4);
        assertThat(content.get(0).path("type").asString()).isEqualTo("text");
        assertThat(content.get(0).path("text").asString()).isEqualTo("图里有什么");
        assertThat(content.get(1).path("type").asString()).isEqualTo("image_url");
        assertThat(content.get(1).path("image_url").path("url").asString()).isEqualTo("data:image/png;base64,AQID");
        assertThat(content.get(2).path("image_url").path("url").asString()).isEqualTo("https://cdn.example.com/cat.jpg");
        assertThat(content.get(2).path("image_url").path("detail").asString()).isEqualTo("high");
        assertThat(content.get(3).path("image_url").has("detail")).isFalse();
    }

    @Test
    void shouldRoundTripToolCalls() {
        server.respond(exchange -> FakeModelServer.json(exchange, 200, """
                {"model":"m","choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                 "tool_calls":[{"id":"call_1","type":"function",
                   "function":{"name":"get_weather","arguments":"{\\"city\\":\\"杭州\\"}"}}]}}]}
                """));
        ChatRequest first = ChatRequest.builder().user("杭州天气").tool(WEATHER).build();

        ChatResponse response = model.chat(first);

        assertThat(response.finishReason()).isEqualTo(FinishReason.TOOL_CALLS);
        assertThat(response.toolCalls()).containsExactly(new ToolCall("call_1", "get_weather", "{\"city\":\"杭州\"}"));
        JsonNode tools = OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body()).path("tools");
        assertThat(tools.get(0).path("function").path("parameters").path("required").get(0).asString())
                .isEqualTo("city");

        server.respond(exchange -> FakeModelServer.json(exchange, 200,
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"晴\"}}]}"));
        ChatResponse second = model.chat(first.toBuilder()
                .message(response.toMessage())
                .message(ChatMessage.toolResult("call_1", "{\"weather\":\"sunny\"}"))
                .build());

        assertThat(second.text()).isEqualTo("晴");
        assertThat(second.modelId()).isEqualTo("deepseek-chat");
        JsonNode messages = OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body()).path("messages");
        assertThat(messages.get(1).path("content").isNull()).isTrue();
        assertThat(messages.get(1).path("tool_calls").get(0).path("function").path("arguments").asString())
                .isEqualTo("{\"city\":\"杭州\"}");
        assertThat(messages.get(2).path("role").asString()).isEqualTo("tool");
        assertThat(messages.get(2).path("tool_call_id").asString()).isEqualTo("call_1");
    }

    @Test
    void shouldMapRateLimitAsRetryable() {
        server.respond(exchange -> FakeModelServer.json(exchange, 429,
                "{\"error\":{\"message\":\"slow down\",\"type\":\"rate_limit\"}}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_RATE_LIMITED);
                    assertThat(e.retryable()).isTrue();
                    assertThat(e.httpStatus()).isEqualTo(429);
                    assertThat(e.provider()).isEqualTo("deepseek");
                    assertThat(e.providerDetail()).contains("slow down");
                    assertThat(e.getMessage()).doesNotContain("slow down");
                });
    }

    @Test
    void shouldMapQuotaExhaustionAsNonRetryable() {
        server.respond(exchange -> FakeModelServer.json(exchange, 429,
                "{\"error\":{\"message\":\"quota\",\"code\":\"insufficient_quota\"}}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR);
                    assertThat(e.retryable()).isFalse();
                });
    }

    @Test
    void shouldMapContentInspectionFailure() {
        server.respond(exchange -> FakeModelServer.json(exchange, 400,
                "{\"error\":{\"code\":\"data_inspection_failed\",\"message\":\"Input data may contain inappropriate content.\"}}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CONTENT_FORBIDDEN));
    }

    @Test
    void shouldMapNumericContentFilterCode() {
        server.respond(exchange -> FakeModelServer.json(exchange, 400,
                "{\"error\":{\"code\":1301,\"message\":\"sensitive\"}}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CONTENT_FORBIDDEN));
    }

    @Test
    void shouldMapServerErrorsAndAuthFailures() {
        server.respond(exchange -> FakeModelServer.json(exchange, 503, "upstream overloaded"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_UNAVAILABLE);
                    assertThat(e.providerDetail()).contains("upstream overloaded");
                });

        server.respond(exchange -> FakeModelServer.json(exchange, 401, "{\"error\":{\"message\":\"bad key\"}}"));
        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR);
                    assertThat(e.retryable()).isFalse();
                });
    }

    @Test
    void shouldTreatErrorBodyWithOkStatusAsFailure() {
        server.respond(exchange -> FakeModelServer.json(exchange, 200, "{\"error\":{\"message\":\"model not found\"}}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR);
                    assertThat(e.providerDetail()).contains("model not found");
                });
    }

    @Test
    void shouldNotFollowRedirects() {
        server.respond(exchange -> {
            exchange.getResponseHeaders().set("Location", "http://127.0.0.1:1/steal");
            exchange.sendResponseHeaders(302, -1);
        });

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi"))).isInstanceOf(AiException.class);
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    void shouldRejectOversizedResponse() {
        model.close();
        model = new OpenAiCompatibleChatModel(options(ModelCapabilities.DEFAULT, Duration.ofSeconds(5), 100));
        server.respond(exchange -> FakeModelServer.json(exchange, 200,
                "{\"choices\":[{\"message\":{\"content\":\"" + "x".repeat(1000) + "\"}}]}"));

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_PROVIDER_ERROR);
                    assertThat(e.providerDetail()).contains("exceeds 100 bytes");
                });
    }

    @Test
    void shouldTimeOutSlowResponses() {
        model.close();
        model = new OpenAiCompatibleChatModel(options(ModelCapabilities.DEFAULT, Duration.ofMillis(300), 1024));
        server.respond(exchange -> {
            FakeModelServer.sleep(2_000);
            FakeModelServer.json(exchange, 200, "{}");
        });

        assertThatThrownBy(() -> model.chat(ChatRequest.of("hi")))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_TIMEOUT);
                    assertThat(e.retryable()).isTrue();
                });
    }

    @Test
    void shouldReportUnreachableEndpointAsUnavailable() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (OpenAiCompatibleChatModel unreachable = new OpenAiCompatibleChatModel(OpenAiCompatibleOptions.of(
                "local", URI.create("http://127.0.0.1:" + port + "/v1"), null, "assistant", "qwen3"))) {
            assertThatThrownBy(() -> unreachable.chat(ChatRequest.of("hi")))
                    .isInstanceOfSatisfying(AiException.class, e -> {
                        assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_UNAVAILABLE);
                        assertThat(e.retryable()).isTrue();
                    });
        }
    }

    @Test
    void shouldOmitAuthorizationWithoutApiKey() {
        server.respond(exchange -> FakeModelServer.json(exchange, 200,
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"ok\"}}]}"));
        try (OpenAiCompatibleChatModel local = new OpenAiCompatibleChatModel(
                OpenAiCompatibleOptions.of("vllm", server.baseUrl(), " ", "assistant", "qwen3-32b"))) {
            assertThat(local.chat(ChatRequest.of("hi")).text()).isEqualTo("ok");
        }

        assertThat(server.lastRequest().authorization()).isNull();
        assertThat(OpenAiCompatibleCodec.mapper().readTree(server.lastRequest().body()).has("max_tokens")).isFalse();
    }

    @Test
    void shouldRejectUnsupportedCapabilitiesBeforeSending() {
        model.close();
        model = new OpenAiCompatibleChatModel(options(new ModelCapabilities(false, false, false, 8192),
                Duration.ofSeconds(5), 1024));

        assertThatThrownBy(() -> model.chat(ChatRequest.builder().user("hi").tool(WEATHER).build()))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));
        assertThatThrownBy(() -> model.stream(ChatRequest.of("hi"), new RecordingListener()))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));
        assertThatThrownBy(() -> model.chat(ChatRequest.builder()
                .user(List.of(ContentPart.imageData("image/png", "AQID"))).build()))
                .isInstanceOfSatisfying(AiException.class,
                        e -> assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_CAPABILITY_UNSUPPORTED));
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void shouldRejectProviderOptionsOverridingManagedFields() {
        assertThatThrownBy(() -> model.chat(ChatRequest.builder().user("hi").providerOption("model", "x").build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("model");
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void shouldRejectInvalidToolSchema() {
        ToolSpec broken = new ToolSpec("broken", "bad schema", "{not json");

        assertThatThrownBy(() -> model.chat(ChatRequest.builder().user("hi").tool(broken).build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("broken");
    }

    @Test
    void shouldHideApiKeyInToString() {
        assertThat(options(ModelCapabilities.DEFAULT, Duration.ofSeconds(1), 1).toString())
                .doesNotContain("sk-test")
                .contains("******");
    }
}
