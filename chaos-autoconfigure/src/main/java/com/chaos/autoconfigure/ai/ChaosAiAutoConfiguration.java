package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatModels;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.openai.OpenAiCompatibleChatModel;
import com.chaos.ai.openai.OpenAiCompatibleOptions;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * 对话模型自动装配：按 {@code chaos.ai.providers} 与 {@code chaos.ai.models} 注册 {@link ChatModels}。
 *
 * <p>业务代码注入 {@link ChatModels}，按逻辑名称取模型（{@code chatModels.get("assistant")}），
 * 不直接依赖厂商。配置错误（引用了不存在的连接、缺少地址或模型 ID）在启动时失败。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
@AutoConfiguration
@EnableConfigurationProperties(ChaosAiProperties.class)
@ConditionalOnClass(name = {"com.chaos.ai.ChatModels", "tools.jackson.databind.json.JsonMapper"})
public class ChaosAiAutoConfiguration {

    /**
     * 注册全部逻辑模型。容器关闭时由 {@link ChatModels#close()} 释放连接池。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChatModels chaosChatModels(ChaosAiProperties properties) {
        Map<String, ChatModel> models = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, ChaosAiProperties.Model> entry : properties.getModels().entrySet()) {
                models.put(entry.getKey(), createModel(entry.getKey(), entry.getValue(), properties));
            }
            if (properties.getDefaultModel() != null && !models.containsKey(properties.getDefaultModel())) {
                throw invalid("chaos.ai.default-model=" + properties.getDefaultModel() + " 没有对应的模型",
                        "default-model 必须是 chaos.ai.models 下的 key，当前已配置：" + models.keySet(),
                        "修改 chaos.ai.default-model，或在 chaos.ai.models 下补充该模型");
            }
            return new ChatModels(models, properties.getDefaultModel());
        } catch (RuntimeException e) {
            new ChatModels(models, null).close();
            throw e;
        }
    }

    /**
     * 生产环境禁止通过明文 HTTP 把 API Key 发往公网地址。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosAiProductionSafetyVerifier")
    public SmartInitializingSingleton chaosAiProductionSafetyVerifier(ChaosAiProperties properties,
                                                                       Environment environment) {
        return () -> {
            if (!ProductionSafety.isProductionEnvironment(environment)) {
                return;
            }
            ProductionSafety.report(environment, plaintextKeyViolations(properties));
        };
    }

    static List<String> plaintextKeyViolations(ChaosAiProperties properties) {
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, ChaosAiProperties.Provider> entry : properties.getProviders().entrySet()) {
            ChaosAiProperties.Provider provider = entry.getValue();
            URI baseUrl = provider.getBaseUrl();
            if (baseUrl == null || provider.getApiKey() == null || provider.getApiKey().isBlank()
                    || !"http".equalsIgnoreCase(baseUrl.getScheme()) || isInternalHost(baseUrl.getHost())) {
                continue;
            }
            violations.add("chaos-ai: chaos.ai.providers." + entry.getKey() + " 通过明文 HTTP 向 " + baseUrl.getHost()
                    + " 发送 API Key，请改用 https 地址");
        }
        return violations;
    }

    /**
     * 回环、内网 IP、单段主机名（Kubernetes Service 名）与 .local/.internal/.svc 域名视为内网。
     */
    static boolean isInternalHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if ("localhost".equals(normalized) || !normalized.contains(".") && !normalized.contains(":")) {
            return true;
        }
        if (normalized.endsWith(".local") || normalized.endsWith(".internal") || normalized.endsWith(".svc")
                || normalized.endsWith(".svc.cluster.local")) {
            return true;
        }
        if (!normalized.matches("[0-9.]+") && !normalized.contains(":")) {
            return false;
        }
        try {
            InetAddress address = InetAddress.getByName(normalized);
            return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static ChatModel createModel(String name, ChaosAiProperties.Model model, ChaosAiProperties properties) {
        if (model.getProvider() == null || model.getProvider().isBlank()) {
            throw invalid("chaos.ai.models." + name + ".provider 未配置",
                    "每个模型都要指定使用哪个厂商连接",
                    "设置 chaos.ai.models." + name + ".provider 为 chaos.ai.providers 下的某个 key");
        }
        ChaosAiProperties.Provider provider = properties.getProviders().get(model.getProvider());
        if (provider == null) {
            throw invalid("chaos.ai.models." + name + ".provider=" + model.getProvider() + " 没有对应的厂商连接",
                    "已配置的连接：" + properties.getProviders().keySet(),
                    "在 chaos.ai.providers." + model.getProvider() + " 下配置 base-url，或修改模型引用的连接名称");
        }
        if (provider.getBaseUrl() == null) {
            throw invalid("chaos.ai.providers." + model.getProvider() + ".base-url 未配置",
                    "OpenAI 兼容接口需要根地址，例如 https://api.deepseek.com/v1",
                    "设置 chaos.ai.providers." + model.getProvider() + ".base-url");
        }
        if (model.getModel() == null || model.getModel().isBlank()) {
            throw invalid("chaos.ai.models." + name + ".model 未配置",
                    "需要厂商侧的模型 ID，例如 qwen-max、deepseek-chat",
                    "设置 chaos.ai.models." + name + ".model");
        }
        ModelCapabilities capabilities = new ModelCapabilities(model.isTools(), model.isStreaming(), model.isVision(),
                model.getContextWindow());
        long maxBytes = provider.getMaxResponseSize() == null ? 8L * 1024 * 1024
                : provider.getMaxResponseSize().toBytes();
        return switch (provider.getType()) {
            case OPENAI_COMPATIBLE -> new OpenAiCompatibleChatModel(new OpenAiCompatibleOptions(model.getProvider(),
                    provider.getBaseUrl(), provider.getApiKey(), provider.getHeaders(), name, model.getModel(),
                    capabilities, model.getMaxTokens(), provider.getConnectTimeout(), provider.getReadTimeout(),
                    provider.getStreamIdleTimeout(), maxBytes, provider.isStreamUsage(),
                    provider.getContentFilterCodes()));
        };
    }

    private static ChaosDiagnosticException invalid(String problem, String cause, String fix) {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(problem, cause, fix));
    }
}
