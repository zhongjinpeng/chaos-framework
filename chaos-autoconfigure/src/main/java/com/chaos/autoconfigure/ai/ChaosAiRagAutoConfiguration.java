package com.chaos.autoconfigure.ai;

import com.chaos.ai.embedding.EmbeddingModel;
import com.chaos.ai.embedding.EmbeddingModels;
import com.chaos.ai.jdbc.PgVectorStore;
import com.chaos.ai.rag.InMemoryVectorStore;
import com.chaos.ai.rag.KnowledgeAccessResolver;
import com.chaos.ai.rag.KnowledgeBase;
import com.chaos.ai.rag.KnowledgeBases;
import com.chaos.ai.rag.KnowledgeSearchTool;
import com.chaos.ai.rag.TextSplitter;
import com.chaos.ai.rag.VectorStore;
import com.chaos.ai.tool.ToolSource;
import com.chaos.autoconfigure.support.ProductionSafety;
import com.chaos.security.access.AccessSubjectFactory;
import java.util.LinkedHashMap;
import java.util.Map;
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
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 知识库自动装配：按 {@code chaos.ai.rag.knowledge-bases} 注册 {@link KnowledgeBases}，填写了说明的知识库同时注册为助手工具。
 * 检索先按租户隔离，再按当前用户、部门、角色过滤。
 *
 * @author Michael
 * @since 4.4.0
 */
@AutoConfiguration(afterName = {
        "com.chaos.autoconfigure.ai.ChaosAiAutoConfiguration",
        "com.chaos.autoconfigure.security.ChaosSecurityAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration"
})
@EnableConfigurationProperties(ChaosAiRagProperties.class)
@ConditionalOnClass(name = {"com.chaos.ai.rag.KnowledgeBase", "tools.jackson.databind.json.JsonMapper"})
@ConditionalOnProperty(prefix = "chaos.ai.rag", name = "enabled", havingValue = "true")
public class ChaosAiRagAutoConfiguration {

    /**
     * 进程内向量存储，只适合开发。
     */
    @Bean
    @ConditionalOnMissingBean(VectorStore.class)
    @ConditionalOnProperty(prefix = "chaos.ai.rag", name = "store", havingValue = "memory", matchIfMissing = true)
    public InMemoryVectorStore chaosAiInMemoryVectorStore() {
        return new InMemoryVectorStore();
    }

    /**
     * 全部知识库。
     */
    @Bean
    @ConditionalOnMissingBean
    public KnowledgeBases chaosAiKnowledgeBases(ChaosAiRagProperties properties, EmbeddingModels embeddingModels,
                                                ObjectProvider<VectorStore> vectorStore,
                                                ObjectProvider<KnowledgeAccessResolver> accessResolver) {
        VectorStore store = vectorStore.getIfAvailable();
        if (store == null) {
            throw ChaosChatModelsFactory.invalid("chaos.ai.rag.store=pgvector 但没有可用的数据库",
                    "容器中没有唯一的 JdbcOperations 与 PlatformTransactionManager",
                    "引入 spring-boot-starter-jdbc 与 PostgreSQL 驱动并配置数据源，或自行提供 VectorStore Bean");
        }
        KnowledgeAccessResolver resolver = accessResolver.getIfAvailable();
        if (resolver == null) {
            throw ChaosChatModelsFactory.invalid("知识库无法确定访问者的可见范围",
                    "没有启用 chaos-security，也没有 KnowledgeAccessResolver Bean",
                    "引入 chaos-security-starter，或自行提供 KnowledgeAccessResolver Bean");
        }
        Map<String, KnowledgeBase> knowledgeBases = new LinkedHashMap<>();
        properties.getKnowledgeBases().forEach((name, config) -> {
            try {
                EmbeddingModel embeddingModel = embeddingModels.get(config.getEmbedding());
                knowledgeBases.put(name, new KnowledgeBase(name, embeddingModel, store, resolver,
                        new TextSplitter(config.getChunkChars(), config.getChunkOverlapChars()),
                        config.getMinScore()));
            } catch (IllegalArgumentException e) {
                throw ChaosChatModelsFactory.invalid("chaos.ai.rag.knowledge-bases." + name + " 配置无效",
                        e.getMessage(), "检查 embedding 是否为 chaos.ai.embeddings 下的名称，以及片段长度与重叠长度");
            }
        });
        return new KnowledgeBases(knowledgeBases);
    }

    /**
     * 把填写了说明的知识库注册为工具。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosAiKnowledgeTools")
    public ToolSource chaosAiKnowledgeTools(ChaosAiRagProperties properties, KnowledgeBases knowledgeBases) {
        return () -> properties.getKnowledgeBases().entrySet().stream()
                .filter(entry -> entry.getValue().getDescription() != null
                        && !entry.getValue().getDescription().isBlank())
                .map(entry -> new KnowledgeSearchTool(knowledgeBases.get(entry.getKey()),
                        entry.getValue().getToolName() == null ? "search_" + entry.getKey()
                                : entry.getValue().getToolName(),
                        entry.getValue().getDescription(), entry.getValue().getTopK()))
                .toList();
    }

    /**
     * 生产环境禁止使用进程内向量存储。
     */
    @Bean
    @ConditionalOnMissingBean(name = "chaosAiRagProductionSafetyVerifier")
    public SmartInitializingSingleton chaosAiRagProductionSafetyVerifier(Environment environment,
                                                                         ConfigurableListableBeanFactory beanFactory) {
        return () -> {
            if (ProductionSafety.isProductionEnvironment(environment)) {
                ProductionSafety.checkUnsafeDefaultBeans(environment, beanFactory,
                        Map.of(InMemoryVectorStore.class.getName(),
                                "chaos-ai: 知识库保存在进程内，重启后清空、多实例不一致；请设置 chaos.ai.rag.store=pgvector"));
            }
        };
    }

    /**
     * pgvector 存储。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcOperations.class, PlatformTransactionManager.class})
    @ConditionalOnBean({JdbcOperations.class, PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = "chaos.ai.rag", name = "store", havingValue = "pgvector")
    static class PgVectorConfiguration {

        @Bean
        @ConditionalOnMissingBean(VectorStore.class)
        PgVectorStore chaosAiPgVectorStore(JdbcOperations jdbcOperations, PlatformTransactionManager transactionManager,
                                           ChaosAiRagProperties properties) {
            return new PgVectorStore(jdbcOperations, new TransactionTemplate(transactionManager),
                    properties.getTableName(), properties.isIterativeScan());
        }
    }

    /**
     * 按登录用户确定可见范围。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(AccessSubjectFactory.class)
    @ConditionalOnBean(AccessSubjectFactory.class)
    static class SecurityAccessConfiguration {

        @Bean
        @ConditionalOnMissingBean
        KnowledgeAccessResolver chaosAiKnowledgeAccessResolver(AccessSubjectFactory subjects,
                                                               ChaosAiRagProperties properties) {
            return new SecurityKnowledgeAccessResolver(subjects, properties.isTenantRequired(),
                    properties.getUnrestrictedRoles());
        }
    }
}
