package com.chaos.ai.anthropic;

import com.chaos.ai.ModelCapabilities;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Claude（Anthropic Messages API）的连接与模型参数。
 *
 * @param provider          厂商连接名称（{@code chaos.ai.providers} 的 key），用于日志与错误
 * @param baseUrl           接口根地址，不含 {@code /v1}；{@code null} 表示官方地址 {@code https://api.anthropic.com}
 * @param apiKey            API Key，以 {@code x-api-key} 发送
 * @param headers           额外请求头，例如企业网关要求的鉴权头
 * @param modelName         逻辑模型名称（{@code chaos.ai.models} 的 key）
 * @param modelId           模型 ID，例如 {@code claude-opus-5-5}
 * @param capabilities      能力声明
 * @param defaultMaxTokens  请求未指定时的最大输出 token 数；Messages API 必须提供，{@code null} 时取
 *                          {@value #DEFAULT_MAX_TOKENS}。推理（thinking）也计入该上限
 * @param connectTimeout    连接超时
 * @param readTimeout       同步调用（{@code chat}）等待完整结果的超时
 * @param streamIdleTimeout 两次数据之间的最大间隔，超过即视为超时并断开
 * @author Michael
 * @since 4.1.0
 */
public record AnthropicOptions(
        String provider,
        URI baseUrl,
        String apiKey,
        Map<String, String> headers,
        String modelName,
        String modelId,
        ModelCapabilities capabilities,
        Integer defaultMaxTokens,
        Duration connectTimeout,
        Duration readTimeout,
        Duration streamIdleTimeout) {

    /** 未配置最大输出 token 数时的取值，给推理留出余量。 */
    public static final int DEFAULT_MAX_TOKENS = 16000;

    public AnthropicOptions {
        Objects.requireNonNull(provider, "provider");
        if (baseUrl != null) {
            String scheme = baseUrl.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                throw new IllegalArgumentException("baseUrl must be http or https: " + baseUrl);
            }
        }
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey must not be blank for provider " + provider);
        }
        headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
        Objects.requireNonNull(modelName, "modelName");
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("modelId must not be blank for model " + modelName);
        }
        capabilities = capabilities == null ? ModelCapabilities.DEFAULT : capabilities;
        if (defaultMaxTokens != null && defaultMaxTokens <= 0) {
            throw new IllegalArgumentException("defaultMaxTokens must be positive");
        }
        defaultMaxTokens = defaultMaxTokens == null ? DEFAULT_MAX_TOKENS : defaultMaxTokens;
        connectTimeout = positive(connectTimeout, Duration.ofSeconds(10), "connectTimeout");
        readTimeout = positive(readTimeout, Duration.ofSeconds(300), "readTimeout");
        streamIdleTimeout = positive(streamIdleTimeout, Duration.ofSeconds(120), "streamIdleTimeout");
    }

    /**
     * 以官方地址和默认超时（连接 10 秒、同步调用 300 秒、流空闲 120 秒）创建。
     */
    public static AnthropicOptions of(String provider, String apiKey, String modelName, String modelId) {
        return new AnthropicOptions(provider, null, apiKey, Map.of(), modelName, modelId,
                ModelCapabilities.DEFAULT, null, null, null, null);
    }

    @Override
    public String toString() {
        return "AnthropicOptions[provider=" + provider + ", baseUrl="
                + (baseUrl == null ? "<default>" : baseUrl) + ", apiKey=******, headers=" + headers.keySet()
                + ", modelName=" + modelName + ", modelId=" + modelId + ", capabilities=" + capabilities + "]";
    }

    private static Duration positive(Duration value, Duration fallback, String name) {
        if (value == null) {
            return fallback;
        }
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }
}
