package com.chaos.ai.memory;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ProviderPayload;
import com.chaos.ai.ToolCall;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link ChatMessage} 的 JSON 编解码，供需要序列化存储的 {@link ChatMemory} 实现使用。格式稳定，
 * 厂商原始内容（{@link ProviderPayload}）一并保存。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ChatMessageJson {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private ChatMessageJson() {
    }

    public static String encode(ChatMessage message) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("role", message.role().name());
        if (message.content() != null) {
            node.put("content", message.content());
        }
        if (!message.toolCalls().isEmpty()) {
            ArrayNode calls = node.putArray("toolCalls");
            for (ToolCall call : message.toolCalls()) {
                calls.addObject().put("id", call.id()).put("name", call.name()).put("arguments", call.argumentsJson());
            }
        }
        if (message.toolCallId() != null) {
            node.put("toolCallId", message.toolCallId());
        }
        if (message.providerPayload() != null) {
            node.putObject("payload")
                    .put("format", message.providerPayload().format())
                    .put("data", message.providerPayload().data());
        }
        return MAPPER.writeValueAsString(node);
    }

    public static ChatMessage decode(String json) {
        JsonNode node = MAPPER.readTree(json);
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode call : node.path("toolCalls")) {
            calls.add(new ToolCall(call.path("id").asString(), call.path("name").asString(),
                    call.path("arguments").asString()));
        }
        JsonNode payload = node.path("payload");
        return new ChatMessage(ChatMessage.Role.valueOf(node.path("role").asString()),
                node.hasNonNull("content") ? node.get("content").asString() : null,
                calls,
                node.hasNonNull("toolCallId") ? node.get("toolCallId").asString() : null,
                payload.isObject() ? new ProviderPayload(payload.path("format").asString(),
                        payload.path("data").asString()) : null);
    }
}
