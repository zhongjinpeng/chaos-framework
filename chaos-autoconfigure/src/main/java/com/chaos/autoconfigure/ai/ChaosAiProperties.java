package com.chaos.autoconfigure.ai;

import com.chaos.ai.StructuredOutputMode;
import com.chaos.ai.openai.OpenAiCompatibleOptions;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.io.Resource;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * 对话模型配置：{@code providers} 描述厂商连接，{@code models} 描述业务使用的逻辑模型。
 *
 * <pre>
 * chaos:
 *   ai:
 *     default-model: assistant
 *     providers:
 *       qwen:
 *         base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
 *         api-key: ${DASHSCOPE_API_KEY}
 *       local:
 *         base-url: http://vllm.internal:8000/v1
 *     models:
 *       assistant:
 *         provider: qwen
 *         model: qwen-max
 *       sensitive:
 *         provider: local
 *         model: qwen3-32b
 *         tools: false
 * </pre>
 *
 * @author Michael
 * @since 4.1.0
 */
@Validated
@ConfigurationProperties(prefix = "chaos.ai")
public class ChaosAiProperties {

    /**
     * 默认模型名称（{@code models} 下的 key），{@code ChatModels.getDefault()} 返回它；只配置了一个模型时可以不填。
     */
    private String defaultModel;

    /**
     * 厂商连接，key 为连接名称，被 {@code models.*.provider} 引用。
     */
    private Map<String, Provider> providers = new LinkedHashMap<>();

    /**
     * 逻辑模型，key 为业务代码使用的名称（例如 {@code assistant}）。
     */
    private Map<String, @Valid Model> models = new LinkedHashMap<>();

    /**
     * 按租户、用户的每日 token 配额。
     */
    @Valid
    @NotNull
    private Quota quota = new Quota();

    /**
     * 输入脱敏的自定义规则，作用于开启了 {@code mask-input} 的模型。
     */
    @Valid
    @NotNull
    private Masking masking = new Masking();

    /**
     * 模型调用审计。
     */
    private Audit audit = new Audit();

    /**
     * 对话助手的会话历史存储。
     */
    @Valid
    @NotNull
    private Memory memory = new Memory();

    /**
     * 对话助手，key 为助手名称（字母、数字、下划线、短横线），通过 {@code ChatAssistants.get(name)} 获取。
     */
    @NotNull
    private Map<String, @Valid Assistant> assistants = new LinkedHashMap<>();

    /**
     * 提示词版本与灰度发布。
     */
    @Valid
    @NotNull
    private Prompts prompts = new Prompts();

    /**
     * 向量模型，key 为业务使用的名称，通过 {@code EmbeddingModels.get(name)} 获取，被知识库引用。
     */
    @NotNull
    private Map<String, @Valid Embedding> embeddings = new LinkedHashMap<>();

    public Prompts getPrompts() {
        return prompts;
    }

    public void setPrompts(Prompts prompts) {
        this.prompts = prompts == null ? new Prompts() : prompts;
    }

    public Map<String, @Valid Embedding> getEmbeddings() {
        return embeddings;
    }

    public void setEmbeddings(Map<String, Embedding> embeddings) {
        this.embeddings = embeddings == null ? new LinkedHashMap<>() : embeddings;
    }

    public Memory getMemory() {
        return memory;
    }

    public void setMemory(Memory memory) {
        this.memory = memory == null ? new Memory() : memory;
    }

    public Map<String, Assistant> getAssistants() {
        return assistants;
    }

    public void setAssistants(Map<String, Assistant> assistants) {
        this.assistants = assistants == null ? new LinkedHashMap<>() : assistants;
    }

    public Quota getQuota() {
        return quota;
    }

    public void setQuota(Quota quota) {
        this.quota = quota == null ? new Quota() : quota;
    }

    public Masking getMasking() {
        return masking;
    }

    public void setMasking(Masking masking) {
        this.masking = masking == null ? new Masking() : masking;
    }

    public Audit getAudit() {
        return audit;
    }

    public void setAudit(Audit audit) {
        this.audit = audit == null ? new Audit() : audit;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public void setDefaultModel(String defaultModel) {
        this.defaultModel = defaultModel == null || defaultModel.isBlank() ? null : defaultModel.strip();
    }

    public Map<String, Provider> getProviders() {
        return providers;
    }

    public void setProviders(Map<String, Provider> providers) {
        this.providers = providers == null ? new LinkedHashMap<>() : providers;
    }

    public Map<String, Model> getModels() {
        return models;
    }

    public void setModels(Map<String, Model> models) {
        this.models = models == null ? new LinkedHashMap<>() : models;
    }

    /**
     * 厂商接口协议。
     */
    public enum ProviderType {
        /**
         * OpenAI 兼容的 {@code /chat/completions}：通义千问、DeepSeek、智谱、Kimi、豆包，
         * 以及 vLLM、Ollama、Xinference、SGLang 等私有化部署。
         */
        OPENAI_COMPATIBLE,
        /**
         * Claude（Anthropic Messages API），使用官方 SDK，需要额外引入 {@code com.anthropic:anthropic-java}。
         */
        ANTHROPIC
    }

    /**
     * 厂商连接。
     */
    public static class Provider {

        /**
         * 接口协议。
         */
        private ProviderType type = ProviderType.OPENAI_COMPATIBLE;

        /**
         * 接口根地址。OpenAI 兼容接口到版本号为止，例如 {@code https://api.deepseek.com/v1}、
         * {@code http://ollama:11434/v1}；Claude 不含 {@code /v1}，留空表示官方地址。
         */
        private URI baseUrl;

        /**
         * API Key，私有化部署不需要时留空。请通过环境变量或密钥管理注入，不要写进配置文件。
         */
        private String apiKey;

        /**
         * 额外请求头，例如网关要求的租户标识。
         */
        private Map<String, String> headers = new LinkedHashMap<>();

        /**
         * 连接超时。
         */
        private Duration connectTimeout = Duration.ofSeconds(10);

        /**
         * 非流式请求等待完整响应的超时；流式请求等待响应头的超时。推理模型生成长回复较慢，不宜设得过短。
         */
        private Duration readTimeout = Duration.ofSeconds(120);

        /**
         * 流式响应两次数据之间允许的最大间隔，超过即断开并报超时。
         */
        private Duration streamIdleTimeout = Duration.ofSeconds(60);

        /**
         * 非流式响应体上限。
         */
        private DataSize maxResponseSize = DataSize.ofMegabytes(8);

        /**
         * 流式请求是否要求返回用量（{@code stream_options.include_usage}）；旧版服务不识别该字段报错时关闭。
         */
        private boolean streamUsage = true;

        /**
         * 表示“内容审核未通过”的厂商错误码；命中时抛出 {@code AI_CONTENT_FORBIDDEN} 而不是通用错误。
         */
        private Set<String> contentFilterCodes = new LinkedHashSet<>(
                OpenAiCompatibleOptions.DEFAULT_CONTENT_FILTER_CODES);

        public ProviderType getType() {
            return type;
        }

        public void setType(ProviderType type) {
            this.type = type;
        }

        public URI getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(URI baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public Map<String, String> getHeaders() {
            return headers;
        }

        public void setHeaders(Map<String, String> headers) {
            this.headers = headers == null ? new LinkedHashMap<>() : headers;
        }

        public Duration getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Duration getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
        }

        public Duration getStreamIdleTimeout() {
            return streamIdleTimeout;
        }

        public void setStreamIdleTimeout(Duration streamIdleTimeout) {
            this.streamIdleTimeout = streamIdleTimeout;
        }

        public DataSize getMaxResponseSize() {
            return maxResponseSize;
        }

        public void setMaxResponseSize(DataSize maxResponseSize) {
            this.maxResponseSize = maxResponseSize;
        }

        public boolean isStreamUsage() {
            return streamUsage;
        }

        public void setStreamUsage(boolean streamUsage) {
            this.streamUsage = streamUsage;
        }

        public Set<String> getContentFilterCodes() {
            return contentFilterCodes;
        }

        public void setContentFilterCodes(Set<String> contentFilterCodes) {
            this.contentFilterCodes = contentFilterCodes == null ? new LinkedHashSet<>() : contentFilterCodes;
        }

        @Override
        public String toString() {
            return "Provider[type=" + type + ", baseUrl=" + baseUrl + ", apiKey="
                    + (apiKey == null || apiKey.isBlank() ? "<none>" : "******") + "]";
        }
    }

    /**
     * 逻辑模型。
     */
    public static class Model {

        /**
         * 使用的厂商连接名称（{@code providers} 下的 key）。
         */
        private String provider;

        /**
         * 厂商侧的模型 ID，例如 {@code qwen-max}、{@code deepseek-chat}、{@code qwen3:8b}。
         */
        private String model;

        /**
         * 默认最大输出 token 数；不填则不发送，由厂商决定。
         */
        private Integer maxTokens;

        /**
         * 是否支持工具调用。私有化部署的小模型通常需要关闭。
         */
        private boolean tools = true;

        /**
         * 是否支持流式输出。
         */
        private boolean streaming = true;

        /**
         * 是否支持图片输入。
         */
        private boolean vision;

        /**
         * 上下文窗口（token 数），0 表示未声明。
         */
        private int contextWindow;

        /**
         * 本模型调用失败（限流、超时、不可用）时依次尝试的备用模型，取值为 {@code models} 下的其它 key。
         * 备用模型只用自身的连接与能力声明，不再套用它自己的备用列表。
         */
        private List<String> fallbacks = new ArrayList<>();

        /**
         * 发送前是否对用户消息与工具结果脱敏（手机号、身份证号、银行卡号、邮箱及 {@code chaos.ai.masking.rules}）。
         * 公有云模型建议开启；私有化部署的模型数据不出域，可以关闭。
         */
        private boolean maskInput;

        /**
         * 结构化输出方式：{@code JSON_SCHEMA} 由厂商保证格式，{@code JSON_OBJECT} 只保证是 JSON，{@code PROMPT} 只在提示词中要求。
         * 各方式的结果都会在本地校验，不合格时重试。
         */
        private StructuredOutputMode structuredOutput = StructuredOutputMode.JSON_OBJECT;

        /**
         * 价格，配置后记录每次调用的费用；不填则不计费。
         */
        @Valid
        @NotNull
        private Price price = new Price();

        public StructuredOutputMode getStructuredOutput() {
            return structuredOutput;
        }

        public void setStructuredOutput(StructuredOutputMode structuredOutput) {
            this.structuredOutput = structuredOutput;
        }

        public Price getPrice() {
            return price;
        }

        public void setPrice(Price price) {
            this.price = price == null ? new Price() : price;
        }

        public List<String> getFallbacks() {
            return fallbacks;
        }

        public void setFallbacks(List<String> fallbacks) {
            this.fallbacks = fallbacks == null ? new ArrayList<>() : fallbacks;
        }

        public boolean isMaskInput() {
            return maskInput;
        }

        public void setMaskInput(boolean maskInput) {
            this.maskInput = maskInput;
        }

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Integer getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
        }

        public boolean isTools() {
            return tools;
        }

        public void setTools(boolean tools) {
            this.tools = tools;
        }

        public boolean isStreaming() {
            return streaming;
        }

        public void setStreaming(boolean streaming) {
            this.streaming = streaming;
        }

        public boolean isVision() {
            return vision;
        }

        public void setVision(boolean vision) {
            this.vision = vision;
        }

        public int getContextWindow() {
            return contextWindow;
        }

        public void setContextWindow(int contextWindow) {
            this.contextWindow = contextWindow;
        }
    }

    /**
     * 每日 token 配额（输入加输出）。多实例部署时存在 {@code RedissonClient} 则使用 Redis 计数，否则为进程内计数，
     * 后者在生产模式下会被拒绝。
     */
    public static class Quota {

        /**
         * 是否启用配额。
         */
        private boolean enabled;

        /**
         * 每个租户每天可用的 token 数，不填表示不限。
         */
        @Positive
        private Long tenantDailyTokens;

        /**
         * 每个用户每天可用的 token 数，不填表示不限。
         */
        @Positive
        private Long userDailyTokens;

        /**
         * 划分自然日的时区，默认取系统时区。
         */
        private ZoneId zone;

        /**
         * 计数 key 前缀。
         */
        private String keyPrefix = "chaos:ai:quota:";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Long getTenantDailyTokens() {
            return tenantDailyTokens;
        }

        public void setTenantDailyTokens(Long tenantDailyTokens) {
            this.tenantDailyTokens = tenantDailyTokens;
        }

        public Long getUserDailyTokens() {
            return userDailyTokens;
        }

        public void setUserDailyTokens(Long userDailyTokens) {
            this.userDailyTokens = userDailyTokens;
        }

        public ZoneId getZone() {
            return zone;
        }

        public void setZone(ZoneId zone) {
            this.zone = zone;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }
    }

    /**
     * 输入脱敏。内置规则（手机号、身份证号、银行卡号、邮箱）总是生效，这里追加业务自己的规则。
     */
    public static class Masking {

        /**
         * 自定义规则，按顺序在内置规则之后应用。
         */
        @NotNull
        private List<@Valid Rule> rules = new ArrayList<>();

        public List<Rule> getRules() {
            return rules;
        }

        public void setRules(List<Rule> rules) {
            this.rules = rules == null ? new ArrayList<>() : rules;
        }
    }

    /**
     * 自定义脱敏规则。
     */
    public static class Rule {

        /**
         * 规则名称。
         */
        @NotBlank
        private String name;

        /**
         * 匹配的正则表达式。
         */
        @NotBlank
        private String pattern;

        /**
         * 替换内容，可引用分组，例如 {@code $1****}。
         */
        private String replacement = "***";

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getPattern() {
            return pattern;
        }

        public void setPattern(String pattern) {
            this.pattern = pattern;
        }

        public String getReplacement() {
            return replacement;
        }

        public void setReplacement(String replacement) {
            this.replacement = replacement;
        }
    }

    /**
     * 模型调用审计，需要 chaos-audit（{@code AuditEventPublisher}）。
     */
    public static class Audit {

        /**
         * 是否把每次模型调用写入审计（动作 {@code ai.chat}，含模型、用量与结果，不含提示词与回复内容）。
         */
        private boolean enabled;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * 会话历史存储。存在 {@code RedissonClient} 时使用 Redis，否则使用进程内存储（只适合单实例开发，生产环境启动时拒绝）。
     */
    public static class Memory {

        /**
         * 每个会话最多保存的消息数（包括工具调用与结果），超出时丢弃最早的。
         */
        @Positive
        private int maxMessages = 200;

        /**
         * 会话最后一次写入后的保留时间。
         */
        @NotNull
        private Duration ttl = Duration.ofDays(7);

        /**
         * 存储 key 前缀，完整 key 为 {@code 前缀 + 租户:用户:助手:会话ID}。
         */
        @NotBlank
        private String keyPrefix = "chaos:ai:chat:";

        /**
         * 进程内存储最多保留的会话数，超出时淘汰最久未使用的；Redis 存储忽略此项。
         */
        @Positive
        private int maxConversations = 10_000;

        public int getMaxMessages() {
            return maxMessages;
        }

        public void setMaxMessages(int maxMessages) {
            this.maxMessages = maxMessages;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }

        public String getKeyPrefix() {
            return keyPrefix;
        }

        public void setKeyPrefix(String keyPrefix) {
            this.keyPrefix = keyPrefix;
        }

        public int getMaxConversations() {
            return maxConversations;
        }

        public void setMaxConversations(int maxConversations) {
            this.maxConversations = maxConversations;
        }
    }

    /**
     * 对话助手。
     */
    public static class Assistant {

        /**
         * 使用的逻辑模型（{@code chaos.ai.models} 的 key），为空时使用 {@code chaos.ai.default-model}。
         */
        private String model;

        /**
         * 系统提示词。
         */
        private String systemPrompt;

        /**
         * 可用的工具名称（{@code @AiTool} 的名称），{@code *} 表示全部；默认不提供工具。
         */
        private List<String> tools = new ArrayList<>();

        /**
         * 每轮对话最多连续调用工具的次数。
         */
        @Positive
        private int maxToolRounds = 8;

        /**
         * 每次请求最多带上的历史消息数。
         */
        @Positive
        private int maxHistoryMessages = 40;

        /**
         * 单个工具结果的最大字符数，超出截断。
         */
        @Positive
        private int maxToolResultChars = 20_000;

        /**
         * 每次模型调用的最大输出 token 数，为空时使用模型配置。
         */
        @Positive
        private Integer maxTokens;

        /**
         * 系统提示词的名称（{@code chaos.ai.prompts}），按会话选择正式或灰度版本；与 {@code system-prompt} 二选一。
         */
        private String prompt;

        /**
         * 提示词模板的变量值。
         */
        private Map<String, String> promptVariables = new LinkedHashMap<>();

        public String getPrompt() {
            return prompt;
        }

        public void setPrompt(String prompt) {
            this.prompt = prompt;
        }

        public Map<String, String> getPromptVariables() {
            return promptVariables;
        }

        public void setPromptVariables(Map<String, String> promptVariables) {
            this.promptVariables = promptVariables == null ? new LinkedHashMap<>() : promptVariables;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getSystemPrompt() {
            return systemPrompt;
        }

        public void setSystemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
        }

        public List<String> getTools() {
            return tools;
        }

        public void setTools(List<String> tools) {
            this.tools = tools == null ? new ArrayList<>() : tools;
        }

        public int getMaxToolRounds() {
            return maxToolRounds;
        }

        public void setMaxToolRounds(int maxToolRounds) {
            this.maxToolRounds = maxToolRounds;
        }

        public int getMaxHistoryMessages() {
            return maxHistoryMessages;
        }

        public void setMaxHistoryMessages(int maxHistoryMessages) {
            this.maxHistoryMessages = maxHistoryMessages;
        }

        public int getMaxToolResultChars() {
            return maxToolResultChars;
        }

        public void setMaxToolResultChars(int maxToolResultChars) {
            this.maxToolResultChars = maxToolResultChars;
        }

        public Integer getMaxTokens() {
            return maxTokens;
        }

        public void setMaxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
        }
    }

    /**
     * 模型单价，单位为每百万 token。
     */
    public static class Price {

        /**
         * 币种，例如 {@code CNY}、{@code USD}。不同币种分开统计，不做换算。
         */
        @NotBlank
        private String currency = "CNY";

        /**
         * 输入单价，与输出单价同时配置才会计费。
         */
        @PositiveOrZero
        private BigDecimal inputPerMillion;

        /**
         * 输出单价，与输入单价同时配置才会计费。
         */
        @PositiveOrZero
        private BigDecimal outputPerMillion;

        /**
         * 命中缓存的输入单价，不填表示与输入单价相同。
         */
        @PositiveOrZero
        private BigDecimal cachedInputPerMillion;

        @AssertTrue(message = "price.input-per-million and price.output-per-million must be configured together")
        boolean isPriceComplete() {
            return (inputPerMillion == null) == (outputPerMillion == null)
                    && (cachedInputPerMillion == null || inputPerMillion != null);
        }

        public String getCurrency() {
            return currency;
        }

        public void setCurrency(String currency) {
            this.currency = currency;
        }

        public BigDecimal getInputPerMillion() {
            return inputPerMillion;
        }

        public void setInputPerMillion(BigDecimal inputPerMillion) {
            this.inputPerMillion = inputPerMillion;
        }

        public BigDecimal getOutputPerMillion() {
            return outputPerMillion;
        }

        public void setOutputPerMillion(BigDecimal outputPerMillion) {
            this.outputPerMillion = outputPerMillion;
        }

        public BigDecimal getCachedInputPerMillion() {
            return cachedInputPerMillion;
        }

        public void setCachedInputPerMillion(BigDecimal cachedInputPerMillion) {
            this.cachedInputPerMillion = cachedInputPerMillion;
        }
    }

    /**
     * 提示词存储。
     */
    public enum PromptStore {
        /** 配置文件，随应用发布。 */
        CONFIG,
        /** 数据库，可以在线发布新版本；表结构见 {@code db/chaos-ai-prompt-schema-*.sql}。 */
        JDBC
    }

    /**
     * 提示词版本与灰度发布。
     */
    public static class Prompts {

        /**
         * 存储方式。
         */
        @NotNull
        private PromptStore store = PromptStore.CONFIG;

        /**
         * 数据库存储时发布信息的本地缓存时间，也是新版本生效的最长延迟。
         */
        @NotNull
        private Duration releaseCacheTtl = Duration.ofSeconds(30);

        /**
         * 配置文件中的提示词，key 为提示词名称；只用于 {@code store=config}。
         */
        @NotNull
        private Map<String, @Valid Prompt> templates = new LinkedHashMap<>();

        public PromptStore getStore() {
            return store;
        }

        public void setStore(PromptStore store) {
            this.store = store;
        }

        public Duration getReleaseCacheTtl() {
            return releaseCacheTtl;
        }

        public void setReleaseCacheTtl(Duration releaseCacheTtl) {
            this.releaseCacheTtl = releaseCacheTtl;
        }

        public Map<String, @Valid Prompt> getTemplates() {
            return templates;
        }

        public void setTemplates(Map<String, Prompt> templates) {
            this.templates = templates == null ? new LinkedHashMap<>() : templates;
        }
    }

    /**
     * 一个提示词的全部版本与发布信息。
     */
    public static class Prompt {

        /**
         * 正式版本；只有一个版本时可以不填。
         */
        private String active;

        /**
         * 灰度版本。
         */
        private String candidate;

        /**
         * 灰度比例，0 到 100。同一会话始终使用同一版本。
         */
        @Min(0)
        @Max(100)
        private int candidatePercent = 0;

        /**
         * 版本内容，key 为版本号；已经使用过的版本不要修改内容，应新增版本。
         */
        @NotEmpty
        private Map<String, @Valid PromptVersion> versions = new LinkedHashMap<>();

        public String getActive() {
            return active;
        }

        public void setActive(String active) {
            this.active = active;
        }

        public String getCandidate() {
            return candidate;
        }

        public void setCandidate(String candidate) {
            this.candidate = candidate;
        }

        public int getCandidatePercent() {
            return candidatePercent;
        }

        public void setCandidatePercent(int candidatePercent) {
            this.candidatePercent = candidatePercent;
        }

        public Map<String, @Valid PromptVersion> getVersions() {
            return versions;
        }

        public void setVersions(Map<String, PromptVersion> versions) {
            this.versions = versions == null ? new LinkedHashMap<>() : versions;
        }
    }

    /**
     * 提示词版本内容，{@code content} 与 {@code location} 二选一。
     */
    public static class PromptVersion {

        /**
         * 模板内容，变量写作 {@code {{name}}}。
         */
        private String content;

        /**
         * 模板文件位置，例如 {@code classpath:prompts/service-v2.md}，按 UTF-8 读取。
         */
        private Resource location;

        public String getContent() {
            return content;
        }

        public void setContent(String content) {
            this.content = content;
        }

        public Resource getLocation() {
            return location;
        }

        public void setLocation(Resource location) {
            this.location = location;
        }
    }

    /**
     * 向量模型，使用 OpenAI 兼容的 {@code /embeddings} 接口。
     */
    public static class Embedding {

        /**
         * 使用的厂商连接名称（{@code providers} 下的 key），必须是 OpenAI 兼容类型。
         */
        @NotBlank
        private String provider;

        /**
         * 厂商侧的模型 ID，例如 {@code text-embedding-v4}、{@code bge-m3}。
         */
        @NotBlank
        private String model;

        /**
         * 要求的向量维度，不填使用模型默认维度。必须与向量表的列维度一致。
         */
        @Positive
        private Integer dimensions;

        /**
         * 单次请求的最大文本数，各厂商上限不同。
         */
        @Positive
        private int batchSize = 10;

        /**
         * 发送前是否脱敏，规则与对话模型相同。
         */
        private boolean maskInput;

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public Integer getDimensions() {
            return dimensions;
        }

        public void setDimensions(Integer dimensions) {
            this.dimensions = dimensions;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public boolean isMaskInput() {
            return maskInput;
        }

        public void setMaskInput(boolean maskInput) {
            this.maskInput = maskInput;
        }
    }
}
