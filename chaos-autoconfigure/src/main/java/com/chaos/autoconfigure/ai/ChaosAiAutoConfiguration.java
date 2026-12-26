package com.chaos.autoconfigure.ai;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatModels;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.assistant.ChatAssistants;
import com.chaos.ai.audit.AuditAiCallListener;
import com.chaos.ai.audit.AuditToolCallListener;
import com.chaos.ai.embedding.EmbeddingModels;
import com.chaos.ai.jdbc.JdbcPromptRepository;
import com.chaos.ai.memory.ChatMemory;
import com.chaos.ai.memory.InMemoryChatMemory;
import com.chaos.ai.micrometer.MicrometerAiCallListener;
import com.chaos.ai.prompt.PromptRepository;
import com.chaos.ai.prompt.PromptTemplate;
import com.chaos.ai.prompt.Prompts;
import com.chaos.ai.redis.RedisChatMemory;
import com.chaos.ai.redis.RedisTokenUsageStore;
import com.chaos.ai.support.AiCallListener;
import com.chaos.ai.support.InMemoryTokenUsageStore;
import com.chaos.ai.support.TokenQuota;
import com.chaos.ai.support.TokenQuotaLimits;
import com.chaos.ai.support.TokenUsageStore;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.ai.support.ToolCallListener;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.ai.tool.ToolSource;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.autoconfigure.support.ProductionSafety;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executor;
import java.util.function.Function;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.util.ClassUtils;

/**
 * 对话模型自动装配：按 {@code chaos.ai.providers} 与 {@code chaos.ai.models} 注册 {@link ChatModels}。
 *
 * <p>业务代码注入 {@link ChatModels}，按逻辑名称取模型（{@code chatModels.get("assistant")}），
 * 不直接依赖厂商。配置错误（引用了不存在的连接或模型、缺少地址或模型 ID）在启动时失败。</p>
 *
 * <ul>
 *     <li>存在 {@code MeterRegistry} 时记录调用次数、耗时与 token 用量指标。</li>
 *     <li>{@code chaos.ai.audit.enabled=true} 且存在 {@code AuditEventPublisher} 时写入调用审计。</li>
 *     <li>{@code chaos.ai.quota.enabled=true} 时按租户、用户限制每日 token；存在 {@code RedissonClient} 时用 Redis 计数。</li>
 *     <li>{@code chaos.ai.assistants.*} 注册对话助手（{@link ChatAssistants}），工具来自容器中带 {@code @AiTool}
 *     的方法，会话历史存储在 {@link ChatMemory}（存在 {@code RedissonClient} 时用 Redis）。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfigurationV4",
        "com.chaos.autoconfigure.redis.ChaosRedisAutoConfiguration",
        "com.chaos.autoconfigure.audit.ChaosAuditAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration"
})
@EnableConfigurationProperties(ChaosAiProperties.class)
@ConditionalOnClass(name = {"com.chaos.ai.ChatModels", "tools.jackson.databind.json.JsonMapper"})
public class ChaosAiAutoConfiguration {

    private static final String QUOTA_PREFIX = "chaos.ai.quota";

    /**
     * 注册全部逻辑模型。容器关闭时由 {@link ChatModels#close()} 释放连接池。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChatModels chaosChatModels(ChaosAiProperties properties, ObjectProvider<AiCallListener> listeners,
                                      ObjectProvider<TokenQuota> quota) {
        return ChaosChatModelsFactory.create(properties, listeners.orderedStream().toList(), quota.getIfAvailable());
    }

    /**
     * 在运行期创建模型。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChatModelsFactory chaosChatModelsFactory(ObjectProvider<AiCallListener> listeners,
                                                    ObjectProvider<TokenQuota> quota) {
        return properties -> ChaosChatModelsFactory.create(properties, listeners.orderedStream().toList(),
                quota.getIfAvailable());
    }

    /**
     * 每日 token 配额。容器中有 {@link TokenQuotaLimits} 时由它给出各租户的上限，否则使用配置里的。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    public TokenQuota chaosAiTokenQuota(ChaosAiProperties properties, TokenUsageStore store,
                                        ObjectProvider<Clock> clock, ObjectProvider<TokenQuotaLimits> limits) {
        ChaosAiProperties.Quota quota = properties.getQuota();
        TokenQuotaLimits custom = limits.getIfAvailable();
        if (custom != null) {
            return new TokenQuota(store, custom, quota.getKeyPrefix(), clock.getIfAvailable(Clock::systemUTC),
                    quota.getZone() == null ? ZoneId.systemDefault() : quota.getZone());
        }
        if (quota.getTenantDailyTokens() == null && quota.getUserDailyTokens() == null) {
            throw ChaosChatModelsFactory.invalid("chaos.ai.quota.enabled=true 但没有设置任何上限",
                    "tenant-daily-tokens 与 user-daily-tokens 都为空，配额不会生效",
                    "设置 chaos.ai.quota.tenant-daily-tokens 或 chaos.ai.quota.user-daily-tokens，或关闭 chaos.ai.quota.enabled");
        }
        return new TokenQuota(store, quota.getTenantDailyTokens(), quota.getUserDailyTokens(), quota.getKeyPrefix(),
                clock.getIfAvailable(Clock::systemUTC), quota.getZone() == null ? ZoneId.systemDefault()
                        : quota.getZone());
    }

    /**
     * 容器中全部 {@code @AiTool} 工具，首次使用时才收集，避免工具 Bean 依赖助手时出现循环依赖。
     */
    @Bean
    @ConditionalOnMissingBean
    public ToolRegistry chaosAiToolRegistry(ConfigurableListableBeanFactory beanFactory,
                                            ObjectProvider<ToolSource> sources) {
        return ToolRegistry.lazy(() -> {
            List<ToolCallback> tools = new ArrayList<>(AiToolBeans.collect(beanFactory));
            sources.orderedStream().forEach(source -> tools.addAll(source.tools()));
            return tools;
        });
    }

    /**
     * 向量模型，被知识库引用。
     */
    @Bean
    @ConditionalOnMissingBean
    public EmbeddingModels chaosEmbeddingModels(ChaosAiProperties properties) {
        return ChaosChatModelsFactory.embeddings(properties);
    }

    /**
     * 配置文件中的提示词。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "chaos.ai.prompts", name = "store", havingValue = "config", matchIfMissing = true)
    public PromptRepository chaosAiPromptRepository(ChaosAiProperties properties) {
        return ChaosChatModelsFactory.prompts(properties.getPrompts());
    }

    /**
     * 提示词入口。
     */
    @Bean
    @ConditionalOnMissingBean
    public Prompts chaosAiPrompts(ObjectProvider<PromptRepository> repository) {
        PromptRepository available = repository.getIfAvailable();
        if (available == null) {
            throw ChaosChatModelsFactory.invalid("chaos.ai.prompts.store=jdbc 但没有可用的数据库",
                    "容器中没有 JdbcOperations", "引入 spring-boot-starter-jdbc 并配置数据源，或改用 store=config");
        }
        return new Prompts(available);
    }

    /**
     * 按 {@code chaos.ai.assistants} 注册助手。流式对话的工作线程带上请求上下文与 Spring Security 上下文。
     */
    @Bean
    @ConditionalOnMissingBean
    public ChatAssistants chaosChatAssistants(ChaosAiProperties properties, ChatModels chatModels,
                                              ChatMemory chatMemory, ToolRegistry toolRegistry,
                                              Prompts prompts,
                                              ObjectProvider<ToolCallListener> toolCallListeners) {
        Map<String, ChatAssistant> assistants = new LinkedHashMap<>();
        Executor executor = assistantExecutor();
        properties.getAssistants().forEach((name, config) -> {
            ChatAssistant.Builder builder = ChatAssistant.builder(assistantModel(name, config.getModel(), chatModels))
                    .name(name)
                    .system(config.getSystemPrompt())
                    .memory(chatMemory)
                    .maxToolRounds(config.getMaxToolRounds())
                    .maxHistoryMessages(config.getMaxHistoryMessages())
                    .maxToolResultChars(config.getMaxToolResultChars())
                    .maxTokens(config.getMaxTokens())
                    .toolCallListeners(toolCallListeners.orderedStream().toList())
                    .keyPrefix(properties.getMemory().getKeyPrefix())
                    .executor(executor);
            if (config.getPrompt() != null && !config.getPrompt().isBlank()) {
                builder.prompt(assistantPrompt(name, config, properties.getPrompts(), prompts));
            }
            if (!config.getTools().isEmpty()) {
                List<String> toolNames = List.copyOf(config.getTools());
                builder.tools(() -> toolRegistry.select(toolNames));
            }
            assistants.put(name, builder.build());
        });
        return new ChatAssistants(assistants);
    }

    /**
     * 启动完成前解析每个助手的工具，名称写错时启动失败而不是等到第一次对话。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosChatAssistantsVerifier")
    public SmartInitializingSingleton chaosChatAssistantsVerifier(ObjectProvider<ChatAssistants> assistants) {
        return () -> assistants.ifAvailable(registry -> {
            for (String name : registry.names()) {
                try {
                    registry.get(name).toolSpecs();
                } catch (IllegalArgumentException | IllegalStateException e) {
                    throw ChaosChatModelsFactory.invalid("对话助手 '" + name + "' 的工具配置无效", e.getMessage(),
                            "检查 chaos.ai.assistants." + name + ".tools 是否与 @AiTool 的名称一致，工具名称不能重复");
                }
            }
        });
    }

    /**
     * 渲染后的提示词沿用原来的名称与版本，指标与审计才能按版本对比效果。
     */
    private static Function<String, PromptTemplate> assistantPrompt(String assistant,
            ChaosAiProperties.Assistant config, ChaosAiProperties.Prompts promptProperties, Prompts prompts) {
        if (config.getSystemPrompt() != null && !config.getSystemPrompt().isBlank()) {
            throw ChaosChatModelsFactory.invalid("对话助手 '" + assistant + "' 同时配置了 prompt 与 system-prompt",
                    "两者都是系统提示词，无法确定使用哪一个",
                    "只保留 chaos.ai.assistants." + assistant + ".prompt 或 system-prompt");
        }
        Map<String, String> variables = Map.copyOf(config.getPromptVariables());
        Function<PromptTemplate, PromptTemplate> render = template ->
                new PromptTemplate(template.name(), template.version(), template.render(variables));
        if (promptProperties.getStore() == ChaosAiProperties.PromptStore.CONFIG) {
            // 内容随应用发布，启动时逐个版本渲染一遍；数据库中的内容会变化，只能在使用时检查
            ChaosAiProperties.Prompt configured = promptProperties.getTemplates().get(config.getPrompt());
            try {
                if (configured == null) {
                    render.apply(prompts.get(config.getPrompt()));
                } else {
                    configured.getVersions().keySet()
                            .forEach(version -> render.apply(prompts.version(config.getPrompt(), version)));
                }
            } catch (IllegalArgumentException | IllegalStateException | NoSuchElementException e) {
                throw ChaosChatModelsFactory.invalid("对话助手 '" + assistant + "' 的提示词不可用", e.getMessage(),
                        "检查 chaos.ai.assistants." + assistant + ".prompt 与 prompt-variables");
            }
        }
        return conversationKey -> render.apply(prompts.get(config.getPrompt(), conversationKey));
    }

    private static ChatModel assistantModel(String assistant, String modelName, ChatModels chatModels) {
        try {
            return modelName == null || modelName.isBlank() ? chatModels.getDefault() : chatModels.get(modelName);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw ChaosChatModelsFactory.invalid("对话助手 '" + assistant + "' 没有可用的模型",
                    "chaos.ai.assistants." + assistant + ".model=" + modelName + "，已配置的模型: " + chatModels.names(),
                    "把 chaos.ai.assistants." + assistant + ".model 设为 chaos.ai.models 中的名称，或设置 chaos.ai.default-model");
        }
    }

    private static Executor assistantExecutor() {
        Executor virtualThreads = task -> Thread.ofVirtual().name("chaos-ai-assistant").start(task);
        if (ClassUtils.isPresent(SecurityContextExecutors.SECURITY_CLASS, ChaosAiAutoConfiguration.class.getClassLoader())) {
            return SecurityContextExecutors.wrap(virtualThreads);
        }
        return virtualThreads;
    }

    /**
     * 生产环境禁止通过明文 HTTP 把 API Key 发往公网地址，也禁止用进程内计数做配额。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosAiProductionSafetyVerifier")
    public SmartInitializingSingleton chaosAiProductionSafetyVerifier(ChaosAiProperties properties,
                                                                       Environment environment,
                                                                       ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            if (!ProductionSafety.isProductionEnvironment(environment)) {
                return;
            }
            ProductionSafety.report(environment, plaintextKeyViolations(properties));
            Map<String, String> unsafe = new LinkedHashMap<>();
            unsafe.put(InMemoryTokenUsageStore.class.getName(),
                    "chaos-ai: token 配额使用进程内计数，多实例时配额会被放大、重启后清零；"
                            + "请引入 chaos-redis-starter 以使用 Redis 计数");
            if (!properties.getAssistants().isEmpty()) {
                unsafe.put(InMemoryChatMemory.class.getName(),
                        "chaos-ai: 对话历史保存在进程内，多实例时同一会话会丢失上下文、重启后清空；"
                                + "请引入 chaos-redis-starter 以使用 Redis 存储");
            }
            ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory, unsafe);
        };
    }

    /**
     * 存在 {@code RedissonClient} 时用 Redis 共享配额计数。
     *
     * <p>内部配置类之间没有固定的处理顺序，必须声明排在进程内实现之前，否则会被它顶替。
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.redisson.api.RedissonClient")
    @ConditionalOnBean(type = "org.redisson.api.RedissonClient")
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    static class RedisQuotaStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        TokenUsageStore chaosAiTokenUsageStore(RedissonClient redissonClient) {
            return new RedisTokenUsageStore(redissonClient);
        }
    }

    /**
     * 没有 Redis 时的进程内计数，只适用于单实例开发环境。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = QUOTA_PREFIX, name = "enabled", havingValue = "true")
    static class InMemoryQuotaStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        TokenUsageStore chaosAiTokenUsageStore(ObjectProvider<Clock> clock) {
            return new InMemoryTokenUsageStore(clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * 数据库中的提示词。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.jdbc.core.JdbcOperations")
    @ConditionalOnBean(type = "org.springframework.jdbc.core.JdbcOperations")
    @ConditionalOnProperty(prefix = "chaos.ai.prompts", name = "store", havingValue = "jdbc")
    static class JdbcPromptConfiguration {

        @Bean
        @ConditionalOnMissingBean(PromptRepository.class)
        JdbcPromptRepository chaosAiJdbcPromptRepository(JdbcOperations jdbcOperations, ChaosAiProperties properties,
                                                         ObjectProvider<Clock> clock) {
            if (!properties.getPrompts().getTemplates().isEmpty()) {
                throw ChaosChatModelsFactory.invalid("chaos.ai.prompts.store=jdbc 时不能配置 templates",
                        "数据库存储不会读取配置文件中的提示词", "删除 chaos.ai.prompts.templates，或改用 store=config");
            }
            return new JdbcPromptRepository(jdbcOperations, properties.getPrompts().getReleaseCacheTtl(),
                    clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * 存在 {@code RedissonClient} 时用 Redis 保存会话历史。
     *
     * <p>内部配置类之间没有固定的处理顺序，必须声明排在进程内实现之前，否则会被它顶替。
     */
    @Order(Ordered.HIGHEST_PRECEDENCE)
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.redisson.api.RedissonClient")
    @ConditionalOnBean(type = "org.redisson.api.RedissonClient")
    static class RedisChatMemoryConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ChatMemory chaosAiChatMemory(RedissonClient redissonClient, ChaosAiProperties properties) {
            ChaosAiProperties.Memory memory = properties.getMemory();
            return new RedisChatMemory(redissonClient, memory.getMaxMessages(), memory.getTtl());
        }
    }

    /**
     * 没有 Redis 时的进程内会话历史，只适用于单实例开发环境。
     */
    @Configuration(proxyBeanMethods = false)
    static class InMemoryChatMemoryConfiguration {

        @Bean
        @ConditionalOnMissingBean
        ChatMemory chaosAiChatMemory(ChaosAiProperties properties, ObjectProvider<Clock> clock) {
            ChaosAiProperties.Memory memory = properties.getMemory();
            return new InMemoryChatMemory(memory.getMaxConversations(), memory.getMaxMessages(), memory.getTtl(),
                    clock.getIfAvailable(Clock::systemUTC));
        }
    }

    /**
     * 调用指标。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean
        MicrometerAiCallListener chaosAiMetricsListener(MeterRegistry registry) {
            return new MicrometerAiCallListener(registry);
        }
    }

    /**
     * 调用审计。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "com.chaos.audit.AuditEventPublisher")
    @ConditionalOnBean(type = "com.chaos.audit.AuditEventPublisher")
    @ConditionalOnProperty(prefix = "chaos.ai.audit", name = "enabled", havingValue = "true")
    static class AuditConfiguration {

        @Bean
        @ConditionalOnMissingBean
        AuditAiCallListener chaosAiAuditListener(AuditEventPublisher publisher) {
            return new AuditAiCallListener(publisher);
        }

        @Bean
        @ConditionalOnMissingBean
        AuditToolCallListener chaosAiToolAuditListener(AuditEventPublisher publisher) {
            return new AuditToolCallListener(publisher);
        }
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
}
