package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.anthropic.AnthropicChatModel;
import com.chaos.ai.anthropic.AnthropicOptions;

/**
 * 创建 Claude 模型。单独成类，只有在 classpath 上存在 Anthropic SDK 时才会被加载。
 *
 * @author Michael
 * @since 4.1.0
 */
final class AnthropicChatModels {

    static final String SDK_CLASS = "com.anthropic.client.okhttp.AnthropicOkHttpClient";

    private AnthropicChatModels() {
    }

    static ChatModel create(String providerName, ChaosAiProperties.Provider provider, String name,
                            ChaosAiProperties.Model model, ModelCapabilities capabilities) {
        return new AnthropicChatModel(new AnthropicOptions(providerName, provider.getBaseUrl(), provider.getApiKey(),
                provider.getHeaders(), name, model.getModel(), capabilities, model.getMaxTokens(),
                provider.getConnectTimeout(), provider.getReadTimeout(), provider.getStreamIdleTimeout()));
    }
}
