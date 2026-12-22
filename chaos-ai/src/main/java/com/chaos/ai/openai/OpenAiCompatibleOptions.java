package com.chaos.ai.openai;

import com.chaos.ai.ModelCapabilities;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * OpenAI 兼容接口的连接与模型参数。
 *
 * <p>适用于提供 {@code /chat/completions} 接口的厂商与私有化部署：通义千问（DashScope 兼容模式）、DeepSeek、
 * 智谱 GLM、Kimi、豆包，以及 vLLM、Ollama、Xinference、SGLang 等。</p>
 *
 * @param provider           厂商连接名称（{@code chaos.ai.providers} 的 key），用于日志与错误
 * @param baseUrl            接口根地址，到版本号为止，例如 {@code https://api.deepseek.com/v1}
 * @param apiKey             API Key，私有化部署不需要时为 {@code null}；以 {@code Authorization: Bearer} 发送
 * @param headers            额外请求头，例如 Azure 风格的 {@code api-key}
 * @param modelName          逻辑模型名称（{@code chaos.ai.models} 的 key）
 * @param modelId            厂商侧的模型 ID
 * @param capabilities       能力声明
 * @param defaultMaxTokens   请求未指定时使用的最大输出 token 数，{@code null} 表示不发送、由厂商决定
 * @param connectTimeout     连接超时
 * @param readTimeout        非流式请求等待完整响应的超时，流式请求等待响应头的超时
 * @param streamIdleTimeout  流式响应两次数据之间的最大间隔，超过即视为超时并断开
 * @param maxResponseBytes   非流式响应体上限，超过即中止读取
 * @param streamUsage        流式请求是否发送 {@code stream_options.include_usage}；少数旧版服务不识别该字段时关闭
 * @param contentFilterCodes 厂商错误码中表示“内容审核未通过”的取值，命中时抛出
 *                           {@link com.chaos.ai.AiErrorCode#AI_CONTENT_FORBIDDEN}
 * @author Michael
 * @since 4.1.0
 */
public record OpenAiCompatibleOptions(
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
        Duration streamIdleTimeout,
        long maxResponseBytes,
        boolean streamUsage,
        Set<String> contentFilterCodes) {

    /**
     * 常见厂商的内容审核错误码：DashScope {@code data_inspection_failed}、OpenAI/Azure {@code content_filter}、
     * 智谱 {@code 1301}。
     */
    public static final Set<String> DEFAULT_CONTENT_FILTER_CODES =
            Set.of("data_inspection_failed", "content_filter", "content_policy_violation", "1301");

    public OpenAiCompatibleOptions {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(baseUrl, "baseUrl");
        String scheme = baseUrl.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("baseUrl must be http or https: " + baseUrl);
        }
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey;
        headers = headers == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(headers));
        Objects.requireNonNull(modelName, "modelName");
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("modelId must not be blank for model " + modelName);
        }
        capabilities = capabilities == null ? ModelCapabilities.DEFAULT : capabilities;
        if (defaultMaxTokens != null && defaultMaxTokens <= 0) {
            throw new IllegalArgumentException("defaultMaxTokens must be positive");
        }
        connectTimeout = positive(connectTimeout, Duration.ofSeconds(10), "connectTimeout");
        readTimeout = positive(readTimeout, Duration.ofSeconds(120), "readTimeout");
        streamIdleTimeout = positive(streamIdleTimeout, Duration.ofSeconds(60), "streamIdleTimeout");
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be positive");
        }
        contentFilterCodes = contentFilterCodes == null ? DEFAULT_CONTENT_FILTER_CODES
                : Set.copyOf(contentFilterCodes);
    }

    /**
     * 以默认超时（连接 10 秒、读取 120 秒、流空闲 60 秒）和 8 MiB 响应上限创建。
     */
    public static OpenAiCompatibleOptions of(String provider, URI baseUrl, String apiKey, String modelName,
                                             String modelId) {
        return new OpenAiCompatibleOptions(provider, baseUrl, apiKey, Map.of(), modelName, modelId,
                ModelCapabilities.DEFAULT, null, null, null, null, 8L * 1024 * 1024, true, null);
    }

    /**
     * {@code /chat/completions} 的完整地址。
     */
    public URI chatCompletionsUri() {
        return endpoint("/chat/completions");
    }

    /**
     * {@code /embeddings} 的完整地址。
     */
    public URI embeddingsUri() {
        return endpoint("/embeddings");
    }

    private URI endpoint(String path) {
        String base = baseUrl.toString();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return URI.create(base + path);
    }

    @Override
    public String toString() {
        return "OpenAiCompatibleOptions[provider=" + provider + ", baseUrl=" + baseUrl
                + ", apiKey=" + (apiKey == null ? "<none>" : "******")
                + ", headers=" + headers.keySet() + ", modelName=" + modelName + ", modelId=" + modelId
                + ", capabilities=" + capabilities + "]";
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
