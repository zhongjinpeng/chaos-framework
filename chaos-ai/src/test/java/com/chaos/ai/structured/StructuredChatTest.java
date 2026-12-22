package com.chaos.ai.structured;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.StructuredOutputMode;
import com.chaos.ai.ToolSpec;
import com.chaos.ai.anthropic.AnthropicChatModel;
import com.chaos.ai.anthropic.AnthropicOptions;
import com.chaos.ai.openai.OpenAiCompatibleChatModel;
import com.chaos.ai.openai.OpenAiCompatibleOptions;
import com.chaos.ai.testing.FakeModelServer;
import com.chaos.ai.testing.StubChatModel;
import com.chaos.ai.tool.AiField;
import com.chaos.ai.tool.JsonSchemas;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 结构化输出测试：Schema 生成、校验与修复、各厂商请求格式。
 */
class StructuredChatTest {

    private static final String VALID = """
            {"number":"INV-1","amount":12.50,"type":"VAT","date":null,"remark":null,"lines":[{"name":"纸","count":2}]}
            """;

    enum InvoiceType { VAT, PLAIN }

    record Line(String name, int count) {
    }

    record Invoice(@AiField(description = "发票号码") String number, BigDecimal amount, InvoiceType type,
                   Optional<LocalDate> date, @AiField(required = false) String remark, List<Line> lines) {
    }

    record Loose(Map<String, String> attributes) {
    }

    record Node(String name, List<Node> children) {
    }

    @Test
    void shouldConvertOutputToTypedObject() {
        StubChatModel model = new StubChatModel("extract").thenReply("```json\n" + VALID + "\n```");

        StructuredResponse<Invoice> response = StructuredChat.of(model).call(ChatRequest.of("提取"), Invoice.class);

        assertThat(response.attempts()).isEqualTo(1);
        assertThat(response.value().amount()).isEqualByComparingTo("12.5");
        assertThat(response.value().type()).isEqualTo(InvoiceType.VAT);
        assertThat(response.value().date()).isEmpty();
        assertThat(response.value().remark()).isNull();
        assertThat(response.value().lines()).containsExactly(new Line("纸", 2));
    }

    @Test
    void shouldSendValidationErrorsBackForRepair() {
        StubChatModel model = new StubChatModel("extract")
                .thenReply("{\"number\":\"INV-1\",\"amount\":\"12\",\"type\":\"OTHER\",\"date\":null,\"lines\":[{}]}")
                .thenReply(VALID);

        StructuredResponse<Invoice> response = StructuredChat.of(model).call(ChatRequest.of("提取"), Invoice.class);

        assertThat(response.attempts()).isEqualTo(2);
        assertThat(response.usage().totalTokens()).isEqualTo(30);
        assertThat(model.requests.get(1).messages()).hasSize(3);
        assertThat(model.requests.get(1).messages().getLast().content())
                .contains("$.amount: must be number", "$.type: must be one of [VAT, PLAIN]",
                        "$.lines[0].name: must be string");
    }

    @Test
    void shouldFailWithoutLeakingOutputWhenRepairsAreExhausted() {
        StubChatModel model = new StubChatModel("extract").thenReply("手机号 13800000000").thenReply("still not json");

        assertThatThrownBy(() -> StructuredChat.of(model).call(ChatRequest.of("提取"), Invoice.class))
                .isInstanceOfSatisfying(AiException.class, e -> {
                    assertThat(e.aiErrorCode()).isEqualTo(AiErrorCode.AI_OUTPUT_INVALID);
                    assertThat(e.providerDetail()).contains("2 attempt").doesNotContain("138");
                    assertThat(e.retryable()).isFalse();
                });
    }

    @Test
    void shouldRunBusinessValidatorAndWrapNonObjectRoots() {
        StubChatModel model = new StubChatModel("extract")
                .thenReply("{\"value\":[{\"name\":\"a\",\"count\":0}]}")
                .thenReply("{\"value\":[{\"name\":\"a\",\"count\":1}]}");
        StructuredChat chat = StructuredChat.builder(model)
                .validator(value -> ((List<?>) value).stream().map(Line.class::cast)
                        .filter(line -> line.count() < 1).map(line -> line.name() + ": count must be >= 1").toList())
                .build();

        List<Line> lines = chat.call(ChatRequest.of("提取"), new TypeReference<List<Line>>() { }).value();

        assertThat(lines).containsExactly(new Line("a", 1));
        assertThat(model.requests.get(1).messages().getLast().content()).contains("a: count must be >= 1");
    }

    @Test
    void shouldRejectRequestsWithTools() {
        ChatRequest request = ChatRequest.of("x").toBuilder().tool(new ToolSpec("t", "d", "{\"type\":\"object\"}")).build();
        assertThatThrownBy(() -> StructuredChat.of(new StubChatModel("m")).call(request, Line.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void strictSchemaShouldRequireEveryFieldAndDetectUnsupportedTypes() {
        Map<String, Object> schema = JsonSchemas.strictOf(Invoice.class);

        assertThat(schema).containsEntry("additionalProperties", false)
                .containsEntry("required", List.of("number", "amount", "type", "date", "remark", "lines"));
        assertThat(JsonSchemas.isStrict(schema)).isTrue();
        assertThat(JsonSchemas.isStrict(JsonSchemas.strictOf(Loose.class))).isFalse();
        assertThat(JsonSchemas.isStrict(JsonSchemas.strictOf(Node.class))).isFalse();
    }

    @Test
    void openAiRequestShouldFollowTheDeclaredMode() throws Exception {
        JsonNode schemaMode = openAiBody(StructuredOutputMode.JSON_SCHEMA);
        assertThat(schemaMode.at("/response_format/type").stringValue()).isEqualTo("json_schema");
        assertThat(schemaMode.at("/response_format/json_schema/strict").booleanValue()).isTrue();
        assertThat(schemaMode.at("/response_format/json_schema/schema/properties/number/description").stringValue())
                .isEqualTo("发票号码");
        assertThat(schemaMode.at("/messages/0/role").stringValue()).isEqualTo("user");

        JsonNode objectMode = openAiBody(StructuredOutputMode.JSON_OBJECT);
        assertThat(objectMode.at("/response_format/type").stringValue()).isEqualTo("json_object");
        assertThat(objectMode.at("/messages/0/content").stringValue()).contains("JSON Schema", "发票号码");

        JsonNode promptMode = openAiBody(StructuredOutputMode.PROMPT);
        assertThat(promptMode.has("response_format")).isFalse();
        assertThat(promptMode.at("/messages/0/role").stringValue()).isEqualTo("system");
    }

    @Test
    void anthropicRequestShouldUseNativeSchemaOnlyWhenDeclared() throws Exception {
        JsonNode nativeMode = anthropicBody(StructuredOutputMode.JSON_SCHEMA);
        assertThat(nativeMode.at("/output_config/format/type").stringValue()).isEqualTo("json_schema");
        assertThat(nativeMode.at("/output_config/format/schema/additionalProperties").booleanValue()).isFalse();
        assertThat(nativeMode.has("system")).isFalse();

        JsonNode promptMode = anthropicBody(StructuredOutputMode.JSON_OBJECT);
        assertThat(promptMode.has("output_config")).isFalse();
        assertThat(promptMode.at("/system").toString()).contains("JSON Schema");
    }

    private static JsonNode openAiBody(StructuredOutputMode mode) throws Exception {
        try (FakeModelServer server = new FakeModelServer()) {
            server.respond(exchange -> FakeModelServer.json(exchange, 200, JsonMapper.builder().build()
                    .writeValueAsString(Map.of("choices", List.of(Map.of("finish_reason", "stop",
                            "message", Map.of("content", VALID)))))));
            OpenAiCompatibleOptions base = OpenAiCompatibleOptions.of("p", server.baseUrl(), null, "m", "id");
            try (OpenAiCompatibleChatModel model = new OpenAiCompatibleChatModel(new OpenAiCompatibleOptions(
                    base.provider(), base.baseUrl(), null, Map.of(), "m", "id", capabilities(mode), null,
                    null, null, null, base.maxResponseBytes(), true, null))) {
                StructuredChat.of(model).call(ChatRequest.of("提取"), Invoice.class);
            }
            return JsonMapper.builder().build().readTree(server.lastRequest().body());
        }
    }

    private static JsonNode anthropicBody(StructuredOutputMode mode) throws Exception {
        try (FakeModelServer server = new FakeModelServer()) {
            String text = JsonMapper.builder().build().writeValueAsString(VALID);
            server.respond(exchange -> FakeModelServer.sse(exchange, 0,
                    event("message_start", "\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
                            + "\"model\":\"id\",\"content\":[],\"stop_reason\":null,\"stop_sequence\":null,"
                            + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}"),
                    event("content_block_start",
                            "\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}"),
                    event("content_block_delta",
                            "\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":" + text + "}"),
                    event("content_block_stop", "\"index\":0"),
                    event("message_delta", "\"delta\":{\"stop_reason\":\"end_turn\",\"stop_sequence\":null},"
                            + "\"usage\":{\"output_tokens\":2}"),
                    "event: message_stop\ndata: {\"type\":\"message_stop\"}"));
            try (AnthropicChatModel model = new AnthropicChatModel(new AnthropicOptions("p", server.root(), "k",
                    Map.of(), "m", "id", capabilities(mode), null, null, null, null))) {
                StructuredChat.of(model).call(ChatRequest.of("提取"), Invoice.class);
            }
            return JsonMapper.builder().build().readTree(server.lastRequest().body());
        }
    }

    private static String event(String type, String fields) {
        return "event: " + type + "\ndata: {\"type\":\"" + type + "\"," + fields + "}";
    }

    private static ModelCapabilities capabilities(StructuredOutputMode mode) {
        return new ModelCapabilities(true, true, false, 0, mode);
    }
}
