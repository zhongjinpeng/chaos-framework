package com.chaos.ai.structured;

import com.chaos.ai.ChatResponse;
import com.chaos.ai.TokenUsage;

import java.util.Objects;

/**
 * 结构化输出结果。
 *
 * @param value    转换后的对象
 * @param response 最后一次模型响应
 * @param usage    全部尝试（含修复重试）的 token 用量合计
 * @param attempts 调用模型的次数
 * @param <T>      结果类型
 * @author Michael
 * @since 4.4.0
 */
public record StructuredResponse<T>(T value, ChatResponse response, TokenUsage usage, int attempts) {

    public StructuredResponse {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(response, "response");
        Objects.requireNonNull(usage, "usage");
    }
}
