package com.chaos.ai;

import java.util.Objects;

/**
 * 模型描述。
 *
 * @param name         逻辑名称，即 {@code chaos.ai.models} 下的 key，业务代码按它查找模型
 * @param provider     厂商连接名称，即 {@code chaos.ai.providers} 下的 key
 * @param modelId      厂商侧的模型 ID，例如 {@code qwen-max}、{@code deepseek-chat}
 * @param capabilities 能力声明
 * @author Michael
 * @since 4.1.0
 */
public record ModelInfo(String name, String provider, String modelId, ModelCapabilities capabilities) {

    public ModelInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(modelId, "modelId");
        Objects.requireNonNull(capabilities, "capabilities");
    }

    /**
     * 发送前检查请求是否超出模型声明的能力，超出时抛出 {@link AiErrorCode#AI_CAPABILITY_UNSUPPORTED}。
     *
     * @param request 请求
     * @param stream  是否以流式发送
     */
    public void requireSupports(ChatRequest request, boolean stream) {
        if (stream && !capabilities.streaming()) {
            throw new AiException(AiErrorCode.AI_CAPABILITY_UNSUPPORTED, provider,
                    "model '" + name + "' does not support streaming");
        }
        if (!request.tools().isEmpty() && !capabilities.tools()) {
            throw new AiException(AiErrorCode.AI_CAPABILITY_UNSUPPORTED, provider,
                    "model '" + name + "' does not support tool calls");
        }
        if (request.hasMedia() && !capabilities.vision()) {
            throw new AiException(AiErrorCode.AI_CAPABILITY_UNSUPPORTED, provider,
                    "model '" + name + "' does not support vision");
        }
    }
}
