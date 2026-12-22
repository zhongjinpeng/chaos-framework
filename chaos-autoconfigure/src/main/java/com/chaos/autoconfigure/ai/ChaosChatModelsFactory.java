package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatModels;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.embedding.EmbeddingModel;
import com.chaos.ai.embedding.EmbeddingModels;
import com.chaos.ai.openai.OpenAiCompatibleChatModel;
import com.chaos.ai.openai.OpenAiCompatibleEmbeddingModel;
import com.chaos.ai.openai.OpenAiCompatibleOptions;
import com.chaos.ai.prompt.InMemoryPromptRepository;
import com.chaos.ai.prompt.PromptRelease;
import com.chaos.ai.prompt.PromptRepository;
import com.chaos.ai.prompt.PromptTemplate;
import com.chaos.ai.support.AiCallListener;
import com.chaos.ai.support.FallbackChatModel;
import com.chaos.ai.support.MaskingChatModel;
import com.chaos.ai.support.MaskingEmbeddingModel;
import com.chaos.ai.support.ModelPrice;
import com.chaos.ai.support.ObservedChatModel;
import com.chaos.ai.support.QuotaChatModel;
import com.chaos.ai.support.RegexTextMasker;
import com.chaos.ai.support.TextMasker;
import com.chaos.ai.support.TokenQuota;
import com.chaos.core.diagnostic.ChaosDiagnostic;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.PatternSyntaxException;
import org.springframework.util.ClassUtils;

/**
 * 按配置组装 {@link ChatModels}。每个逻辑模型由内向外依次是：
 * 厂商适配器 → 输入脱敏（{@code mask-input}）→ 调用观测（指标、审计）→ 回退（{@code fallbacks}）→ 配额。
 * 脱敏与观测包在具体模型上，回退时按实际调用的模型生效；配额包在最外层，无论由哪个模型完成都计入。
 *
 * @author Michael
 * @since 4.1.0
 */
final class ChaosChatModelsFactory {

    private ChaosChatModelsFactory() {
    }

    static ChatModels create(ChaosAiProperties properties, List<AiCallListener> listeners, TokenQuota quota) {
        Map<String, ChatModel> concrete = new LinkedHashMap<>();
        List<AutoCloseable> resources = new ArrayList<>();
        try {
            TextMasker masker = null;
            for (Map.Entry<String, ChaosAiProperties.Model> entry : properties.getModels().entrySet()) {
                ChatModel model = createAdapter(entry.getKey(), entry.getValue(), properties);
                if (model instanceof AutoCloseable closeable) {
                    resources.add(closeable);
                }
                if (entry.getValue().isMaskInput()) {
                    masker = masker != null ? masker : masker(properties.getMasking());
                    model = new MaskingChatModel(model, masker);
                }
                if (!listeners.isEmpty()) {
                    model = new ObservedChatModel(model, listeners, Clock.systemUTC(),
                            price(entry.getValue().getPrice()));
                }
                concrete.put(entry.getKey(), model);
            }
            if (properties.getDefaultModel() != null && !concrete.containsKey(properties.getDefaultModel())) {
                throw invalid("chaos.ai.default-model=" + properties.getDefaultModel() + " 没有对应的模型",
                        "default-model 必须是 chaos.ai.models 下的 key，当前已配置：" + concrete.keySet(),
                        "修改 chaos.ai.default-model，或在 chaos.ai.models 下补充该模型");
            }
            Map<String, ChatModel> logical = new LinkedHashMap<>();
            for (Map.Entry<String, ChaosAiProperties.Model> entry : properties.getModels().entrySet()) {
                ChatModel model = withFallbacks(entry.getKey(), entry.getValue().getFallbacks(), concrete);
                logical.put(entry.getKey(), quota == null ? model : new QuotaChatModel(model, quota));
            }
            return new ChatModels(logical, properties.getDefaultModel(), resources);
        } catch (RuntimeException e) {
            try {
                new ChatModels(Map.of(), null, resources).close();
            } catch (RuntimeException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private static ChatModel withFallbacks(String name, List<String> fallbacks, Map<String, ChatModel> concrete) {
        if (fallbacks == null || fallbacks.isEmpty()) {
            return concrete.get(name);
        }
        List<ChatModel> chain = new ArrayList<>();
        chain.add(concrete.get(name));
        Set<String> seen = new HashSet<>();
        seen.add(name);
        for (String fallback : fallbacks) {
            if (!concrete.containsKey(fallback)) {
                throw invalid("chaos.ai.models." + name + ".fallbacks 引用了不存在的模型 " + fallback,
                        "备用模型必须是 chaos.ai.models 下的其它 key，当前已配置：" + concrete.keySet(),
                        "修改 chaos.ai.models." + name + ".fallbacks，或在 chaos.ai.models 下补充 " + fallback);
            }
            if (!seen.add(fallback)) {
                throw invalid("chaos.ai.models." + name + ".fallbacks 中 " + fallback + " 重复或指向自身",
                        "同一个模型在回退链中只能出现一次",
                        "从 chaos.ai.models." + name + ".fallbacks 中删除重复项");
            }
            chain.add(concrete.get(fallback));
        }
        return new FallbackChatModel(chain);
    }

    private static ModelPrice price(ChaosAiProperties.Price price) {
        return price.getInputPerMillion() == null ? null : new ModelPrice(price.getCurrency(), price.getInputPerMillion(),
                price.getOutputPerMillion(), price.getCachedInputPerMillion());
    }

    static EmbeddingModels embeddings(ChaosAiProperties properties) {
        Map<String, EmbeddingModel> models = new LinkedHashMap<>();
        List<AutoCloseable> resources = new ArrayList<>();
        properties.getEmbeddings().forEach((name, config) -> {
            String property = "chaos.ai.embeddings." + name;
            ChaosAiProperties.Provider provider = properties.getProviders().get(config.getProvider());
            if (provider == null || provider.getType() != ChaosAiProperties.ProviderType.OPENAI_COMPATIBLE
                    || provider.getBaseUrl() == null) {
                throw invalid(property + ".provider=" + config.getProvider() + " 不可用",
                        "向量模型需要一个配置了 base-url 的 OpenAI 兼容连接，已配置的连接："
                                + properties.getProviders().keySet(),
                        "在 chaos.ai.providers 下配置该连接，或修改 " + property + ".provider");
            }
            long maxBytes = provider.getMaxResponseSize() == null ? 8L * 1024 * 1024
                    : provider.getMaxResponseSize().toBytes();
            OpenAiCompatibleEmbeddingModel adapter = new OpenAiCompatibleEmbeddingModel(new OpenAiCompatibleOptions(
                    config.getProvider(), provider.getBaseUrl(), provider.getApiKey(), provider.getHeaders(), name,
                    config.getModel(), ModelCapabilities.DEFAULT, null, provider.getConnectTimeout(),
                    provider.getReadTimeout(), provider.getStreamIdleTimeout(), maxBytes, provider.isStreamUsage(),
                    provider.getContentFilterCodes()), config.getDimensions(), config.getBatchSize());
            resources.add(adapter);
            models.put(name, config.isMaskInput()
                    ? new MaskingEmbeddingModel(adapter, masker(properties.getMasking())) : adapter);
        });
        return new EmbeddingModels(models, resources);
    }

    static PromptRepository prompts(ChaosAiProperties.Prompts config) {
        List<PromptTemplate> templates = new ArrayList<>();
        Map<String, PromptRelease> releases = new LinkedHashMap<>();
        config.getTemplates().forEach((name, prompt) -> {
            String property = "chaos.ai.prompts.templates." + name;
            try {
                prompt.getVersions().forEach((version, value) ->
                        templates.add(new PromptTemplate(name, version, content(property, version, value))));
                String active = prompt.getActive();
                if (active == null && prompt.getVersions().size() == 1) {
                    active = prompt.getVersions().keySet().iterator().next();
                }
                releases.put(name, new PromptRelease(active, prompt.getCandidate(), prompt.getCandidatePercent()));
            } catch (IllegalArgumentException | NullPointerException e) {
                throw invalid(property + " 配置无效", String.valueOf(e.getMessage()),
                        "检查 active、candidate 与 versions；有多个版本时必须指定 active");
            }
        });
        try {
            return new InMemoryPromptRepository(templates, releases);
        } catch (IllegalArgumentException e) {
            throw invalid("chaos.ai.prompts.templates 配置无效", e.getMessage(),
                    "active 与 candidate 必须是 versions 下的版本号");
        }
    }

    private static String content(String property, String version, ChaosAiProperties.PromptVersion value) {
        if ((value.getContent() == null) == (value.getLocation() == null)) {
            throw invalid(property + ".versions." + version + " 需要且只能配置 content 或 location 之一",
                    "两者都为空或同时配置", "保留其中一个");
        }
        if (value.getContent() != null) {
            return value.getContent();
        }
        try {
            return value.getLocation().getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw invalid(property + ".versions." + version + " 的模板文件无法读取", e.getMessage(),
                    "检查 location=" + value.getLocation().getDescription());
        }
    }

    private static TextMasker masker(ChaosAiProperties.Masking masking) {
        List<RegexTextMasker.Rule> rules = new ArrayList<>();
        for (ChaosAiProperties.Rule rule : masking.getRules()) {
            try {
                rules.add(RegexTextMasker.Rule.of(rule.getName(), rule.getPattern(),
                        rule.getReplacement() == null ? "" : rule.getReplacement()));
            } catch (PatternSyntaxException e) {
                throw invalid("chaos.ai.masking.rules 中的规则 " + rule.getName() + " 不是合法的正则表达式",
                        e.getDescription(), "修改该规则的 pattern");
            }
        }
        return RegexTextMasker.withBuiltIns(rules);
    }

    private static ChatModel createAdapter(String name, ChaosAiProperties.Model model,
                                           ChaosAiProperties properties) {
        if (model.getProvider() == null || model.getProvider().isBlank()) {
            throw invalid("chaos.ai.models." + name + ".provider 未配置",
                    "每个模型都要指定使用哪个厂商连接",
                    "设置 chaos.ai.models." + name + ".provider 为 chaos.ai.providers 下的某个 key");
        }
        String providerName = model.getProvider();
        ChaosAiProperties.Provider provider = properties.getProviders().get(providerName);
        if (provider == null) {
            throw invalid("chaos.ai.models." + name + ".provider=" + providerName + " 没有对应的厂商连接",
                    "已配置的连接：" + properties.getProviders().keySet(),
                    "在 chaos.ai.providers." + providerName + " 下配置连接，或修改模型引用的连接名称");
        }
        if (model.getModel() == null || model.getModel().isBlank()) {
            throw invalid("chaos.ai.models." + name + ".model 未配置",
                    "需要厂商侧的模型 ID，例如 qwen-max、deepseek-chat、claude-opus-5-5",
                    "设置 chaos.ai.models." + name + ".model");
        }
        ModelCapabilities capabilities = new ModelCapabilities(model.isTools(), model.isStreaming(), model.isVision(),
                model.getContextWindow(), model.getStructuredOutput());
        return switch (provider.getType()) {
            case OPENAI_COMPATIBLE -> openAiCompatible(providerName, provider, name, model, capabilities);
            case ANTHROPIC -> anthropic(providerName, provider, name, model, capabilities);
        };
    }

    private static ChatModel openAiCompatible(String providerName, ChaosAiProperties.Provider provider, String name,
                                              ChaosAiProperties.Model model, ModelCapabilities capabilities) {
        if (provider.getBaseUrl() == null) {
            throw invalid("chaos.ai.providers." + providerName + ".base-url 未配置",
                    "OpenAI 兼容接口需要根地址，例如 https://api.deepseek.com/v1",
                    "设置 chaos.ai.providers." + providerName + ".base-url");
        }
        long maxBytes = provider.getMaxResponseSize() == null ? 8L * 1024 * 1024
                : provider.getMaxResponseSize().toBytes();
        return new OpenAiCompatibleChatModel(new OpenAiCompatibleOptions(providerName, provider.getBaseUrl(),
                provider.getApiKey(), provider.getHeaders(), name, model.getModel(), capabilities,
                model.getMaxTokens(), provider.getConnectTimeout(), provider.getReadTimeout(),
                provider.getStreamIdleTimeout(), maxBytes, provider.isStreamUsage(),
                provider.getContentFilterCodes()));
    }

    private static ChatModel anthropic(String providerName, ChaosAiProperties.Provider provider, String name,
                                       ChaosAiProperties.Model model, ModelCapabilities capabilities) {
        if (!ClassUtils.isPresent(AnthropicChatModels.SDK_CLASS, ChaosChatModelsFactory.class.getClassLoader())) {
            throw invalid("chaos.ai.providers." + providerName + ".type=anthropic 需要 Anthropic 官方 SDK",
                    "classpath 上没有 com.anthropic:anthropic-java",
                    "在业务应用中添加依赖 com.anthropic:anthropic-java（版本由 chaos-dependencies 管理）");
        }
        if (provider.getApiKey() == null || provider.getApiKey().isBlank()) {
            throw invalid("chaos.ai.providers." + providerName + ".api-key 未配置",
                    "Claude 接口需要 API Key",
                    "通过环境变量注入，例如 chaos.ai.providers." + providerName + ".api-key: ${ANTHROPIC_API_KEY}");
        }
        return AnthropicChatModels.create(providerName, provider, name, model, capabilities);
    }

    static ChaosDiagnosticException invalid(String problem, String cause, String fix) {
        return new ChaosDiagnosticException(ChaosDiagnostic.of(problem, cause, fix));
    }
}
