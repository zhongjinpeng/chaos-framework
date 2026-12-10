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
}
