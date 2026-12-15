package com.chaos.ai;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 提供给模型的工具定义。
 *
 * @param name                 工具名，只允许字母、数字、下划线和短横线，最长 64 个字符（各家厂商的公共子集）
 * @param description          工具用途说明，模型据此决定何时调用，应写清楚适用场景与参数含义
 * @param parametersJsonSchema 参数的 JSON Schema（对象类型），原样发送给厂商
 * @author Michael
 * @since 4.1.0
 */
public record ToolSpec(String name, String description, String parametersJsonSchema) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("tool name must match [A-Za-z0-9_-]{1,64}: " + name);
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("tool description must not be blank: " + name);
        }
        if (parametersJsonSchema == null || parametersJsonSchema.isBlank()) {
            throw new IllegalArgumentException("tool parameters schema must not be blank: " + name);
        }
    }
}
