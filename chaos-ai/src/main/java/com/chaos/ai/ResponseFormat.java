package com.chaos.ai;

import java.util.Objects;

/**
 * 要求模型输出符合指定 JSON Schema 的 JSON 对象。
 *
 * <p>如何传给厂商取决于 {@link ModelCapabilities#structuredOutput()}；无论哪种方式，模型都可能因长度截断或拒答而不符合，
 * 调用方必须校验结果。</p>
 *
 * @param name       格式名称，只能包含字母、数字、下划线和短横线，最长 64 个字符
 * @param jsonSchema JSON Schema 文本，根类型必须是 object
 * @param strict     Schema 是否满足严格模式（所有字段必填、禁止额外字段），满足时厂商可以在解码阶段强制约束
 * @author Michael
 * @since 4.4.0
 */
public record ResponseFormat(String name, String jsonSchema, boolean strict) {

    public ResponseFormat {
        Objects.requireNonNull(name, "name");
        if (!name.matches("[a-zA-Z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("invalid response format name: " + name);
        }
        if (jsonSchema == null || jsonSchema.isBlank()) {
            throw new IllegalArgumentException("jsonSchema must not be blank");
        }
    }

    /**
     * 追加到系统提示词的格式要求，用于不支持原生 JSON Schema 的模型。
     */
    public String instruction() {
        return "Respond with a single JSON object that conforms to the JSON Schema below. "
                + "Output only the JSON, without explanations or Markdown code fences.\nJSON Schema:\n" + jsonSchema;
    }

    /**
     * 把格式要求追加到系统提示词。
     */
    public String appendTo(String system) {
        return system == null || system.isBlank() ? instruction() : system + "\n\n" + instruction();
    }
}
