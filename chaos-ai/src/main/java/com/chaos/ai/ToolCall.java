package com.chaos.ai;

import java.util.Objects;

/**
 * 模型发起的一次工具调用。
 *
 * @param id            调用 ID，回传工具结果时使用
 * @param name          工具名
 * @param argumentsJson 参数 JSON。模型生成的内容不保证合法，执行前必须解析并按 Schema 校验
 * @author Michael
 * @since 4.1.0
 */
public record ToolCall(String id, String name, String argumentsJson) {

    public ToolCall {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        argumentsJson = argumentsJson == null || argumentsJson.isBlank() ? "{}" : argumentsJson;
    }
}
