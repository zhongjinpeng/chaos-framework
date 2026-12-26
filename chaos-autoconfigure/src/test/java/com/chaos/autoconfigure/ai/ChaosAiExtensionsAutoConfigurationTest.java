package com.chaos.autoconfigure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.ChatModels;
import com.chaos.ai.StructuredOutputMode;
import com.chaos.ai.assistant.ChatAssistants;
import com.chaos.ai.embedding.EmbeddingModels;
import com.chaos.ai.jdbc.JdbcPromptRepository;
import com.chaos.ai.jdbc.PgVectorStore;
import com.chaos.ai.mcp.McpToolServer;
import com.chaos.web.ai.ToolConfirmationController;
import com.chaos.ai.memory.ChatMemory;
import com.chaos.ai.prompt.Prompts;
import com.chaos.ai.rag.InMemoryVectorStore;
import com.chaos.ai.rag.KnowledgeAccess;
import com.chaos.ai.rag.KnowledgeAccessResolver;
import com.chaos.ai.rag.KnowledgeBases;
import com.chaos.ai.rag.VectorStore;
import com.chaos.ai.redis.RedisChatMemory;
import com.chaos.ai.redis.RedisTokenUsageStore;
import com.chaos.ai.redis.RedisToolConfirmationStore;
import com.chaos.ai.support.QuotaChatModel;
import com.chaos.ai.support.TokenUsageStore;
import com.chaos.ai.support.ToolConfirmationStore;
import com.chaos.ai.support.ToolConfirmations;
import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 提示词、价格、知识库与 MCP 的装配。
 */
class ChaosAiExtensionsAutoConfigurationTest {

    private static final AutoConfigurations CONFIGURATIONS = AutoConfigurations.of(ChaosAiAutoConfiguration.class,
            ChaosAiRagAutoConfiguration.class, ChaosAiMcpAutoConfiguration.class);

    private static final String[] MODEL = {
            "chaos.ai.default-model=main",
            "chaos.ai.providers.local.base-url=http://localhost:1/v1",
            "chaos.ai.models.main.provider=local",
            "chaos.ai.models.main.model=m"};

    private static final String[] KNOWLEDGE = {
            "chaos.ai.providers.local.base-url=http://localhost:1/v1",
            "chaos.ai.embeddings.default.provider=local",
            "chaos.ai.embeddings.default.model=bge-m3",
            "chaos.ai.rag.enabled=true",
            "chaos.ai.rag.knowledge-bases.handbook.embedding=default",
            "chaos.ai.rag.knowledge-bases.handbook.description=员工手册"};

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(CONFIGURATIONS);
    private final WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
            .withConfiguration(CONFIGURATIONS).withBean(Tools.class);

    static class Tools {

        @AiTool(description = "查询")
        public String lookup() {
            return "ok";
        }
    }

    @Test
    void modelShouldBindPriceAndStructuredOutput() {
        runner.withPropertyValues(MODEL).withPropertyValues("chaos.ai.models.main.structured-output=json-schema",
                "chaos.ai.models.main.price.input-per-million=2", "chaos.ai.models.main.price.output-per-million=8")
                .run(context -> assertThat(context.getBean(ChatModels.class).getDefault().info().capabilities()
                        .structuredOutput()).isEqualTo(StructuredOutputMode.JSON_SCHEMA));
        runner.withPropertyValues(MODEL).withPropertyValues("chaos.ai.models.main.price.input-per-million=2")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void assistantPromptShouldBeValidatedAtStartup() {
        String[] prompt = {"chaos.ai.prompts.templates.service.versions.v1.content=你是{{company}}的客服",
                "chaos.ai.assistants.service.prompt=service"};
        runner.withPropertyValues(MODEL).withPropertyValues(prompt)
                .withPropertyValues("chaos.ai.assistants.service.prompt-variables.company=某公司")
                .run(context -> {
                    assertThat(context.getBean(ChatAssistants.class).names()).containsExactly("service");
                    assertThat(context.getBean(Prompts.class).get("service").version()).isEqualTo("v1");
                });
        runner.withPropertyValues(MODEL).withPropertyValues(prompt)
                .run(context -> assertDiagnostic(context.getStartupFailure(), "company"));
        runner.withPropertyValues(MODEL).withPropertyValues("chaos.ai.assistants.service.prompt=missing")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "missing"));
        runner.withPropertyValues(MODEL).withPropertyValues(prompt)
                .withPropertyValues("chaos.ai.assistants.service.system-prompt=x")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "system-prompt"));
    }

    @Test
    void promptWithSeveralVersionsShouldRequireActive() {
        runner.withPropertyValues("chaos.ai.prompts.templates.service.versions.v1.content=a",
                        "chaos.ai.prompts.templates.service.versions.v2.content=b")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "active"));
    }

    @Test
    void jdbcPromptStoreShouldRequireDatabase() {
        runner.withPropertyValues("chaos.ai.prompts.store=jdbc")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "JdbcOperations"));
        runner.withPropertyValues("chaos.ai.prompts.store=jdbc")
                .withBean(JdbcOperations.class, () -> Mockito.mock(JdbcOperations.class))
                .run(context -> assertThat(context).hasSingleBean(JdbcPromptRepository.class));
    }

    @Test
    void knowledgeBaseShouldBecomeTool() {
        runner.withPropertyValues(KNOWLEDGE)
                .withBean(KnowledgeAccessResolver.class, () -> () -> KnowledgeAccess.of("t1", Set.of()))
                .run(context -> {
                    assertThat(context).hasSingleBean(InMemoryVectorStore.class);
                    assertThat(context.getBean(EmbeddingModels.class).names()).containsExactly("default");
                    assertThat(context.getBean(KnowledgeBases.class).get("handbook").name()).isEqualTo("handbook");
                    assertThat(context.getBean(ToolRegistry.class).find("search_handbook")).isPresent();
                });
    }

    @Test
    void knowledgeBaseShouldFailWithoutAccessResolverStoreOrEmbedding() {
        runner.withPropertyValues(KNOWLEDGE)
                .run(context -> assertDiagnostic(context.getStartupFailure(), "KnowledgeAccessResolver"));
        runner.withPropertyValues(KNOWLEDGE).withPropertyValues("chaos.ai.rag.store=pgvector")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "pgvector"));
        runner.withPropertyValues(KNOWLEDGE)
                .withPropertyValues("chaos.ai.rag.knowledge-bases.handbook.embedding=other")
                .withBean(KnowledgeAccessResolver.class, () -> () -> KnowledgeAccess.of("t1", Set.of()))
                .run(context -> assertDiagnostic(context.getStartupFailure(), "other"));
    }

    @Test
    void pgVectorShouldReplaceMemoryAndMemoryShouldBeRejectedInProduction() {
        runner.withPropertyValues(KNOWLEDGE).withPropertyValues("chaos.ai.rag.store=pgvector")
                .withBean(KnowledgeAccessResolver.class, () -> () -> KnowledgeAccess.of("t1", Set.of()))
                .withBean(JdbcOperations.class, () -> Mockito.mock(JdbcOperations.class))
                .withBean(PlatformTransactionManager.class, () -> Mockito.mock(PlatformTransactionManager.class))
                .run(context -> assertThat(context.getBean(VectorStore.class)).isInstanceOf(PgVectorStore.class));
        runner.withPropertyValues(KNOWLEDGE).withPropertyValues("spring.profiles.active=prod")
                .withBean(KnowledgeAccessResolver.class, () -> () -> KnowledgeAccess.of("t1", Set.of()))
                .run(context -> assertThat(context.getStartupFailure()).hasStackTraceContaining("进程内"));
    }

    @Test
    void mcpServerShouldOnlyExposeListedTools() {
        webRunner.run(context -> assertThat(context).doesNotHaveBean(McpToolServer.class));
        webRunner.withPropertyValues("chaos.ai.mcp.server.enabled=true", "chaos.ai.mcp.server.tools=lookup")
                .run(context -> {
                    assertThat(context).hasSingleBean(McpToolServer.class).hasSingleBean(ToolConfirmations.class);
                    assertThat(context.getBean(ServletRegistrationBean.class).getUrlMappings().toString())
                            .isEqualTo("[/mcp]");
                });
        webRunner.withPropertyValues("chaos.ai.mcp.server.enabled=true", "chaos.ai.mcp.server.tools=*")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "逐个列出"));
        webRunner.withPropertyValues("chaos.ai.mcp.server.enabled=true", "chaos.ai.mcp.server.tools=nope")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "nope"));
    }

    @Test
    void confirmationEndpointShouldRequireDelegatedClients() {
        var server = webRunner.withPropertyValues("chaos.ai.mcp.server.enabled=true",
                "chaos.ai.mcp.server.tools=lookup");
        server.run(context -> assertThat(context).doesNotHaveBean(ToolConfirmationController.class));
        var enabled = server.withPropertyValues("chaos.ai.mcp.server.confirmation-path=/api/crm/confirmations");
        enabled.run(context -> assertThat(context.getStartupFailure())
                .hasStackTraceContaining("delegated-clients"));
        enabled.withPropertyValues("chaos.ai.mcp.server.delegated-clients=agent-server")
                .run(context -> assertThat(context).hasSingleBean(ToolConfirmationController.class));
    }

    @Test
    void productionShouldRequireAllowedMcpClients() {
        var server = webRunner.withPropertyValues("chaos.ai.mcp.server.enabled=true",
                "chaos.ai.mcp.server.tools=lookup", "chaos.production-safety.production-mode=true");
        for (String blank : new String[] {"chaos.ai.mcp.server.path=/mcp", "chaos.ai.mcp.server.allowed-clients="}) {
            server.withPropertyValues(blank).run(context -> assertThat(context.getStartupFailure()).as(blank)
                    .hasStackTraceContaining("allowed-clients"));
        }
        server.withPropertyValues("chaos.ai.mcp.server.allowed-clients=agent-server")
                .run(context -> assertThat(context.getStartupFailure()).satisfiesAnyOf(
                        failure -> assertThat(failure).isNull(),
                        failure -> assertThat(failure).hasStackTraceContaining("in-memory")));
        server.withPropertyValues("chaos.production-safety.allowed-unsafe-defaults=ai-mcp-any-client")
                .run(context -> assertThat(context.getStartupFailure()).satisfiesAnyOf(
                        failure -> assertThat(failure).isNull(),
                        failure -> assertThat(failure).hasStackTraceContaining("in-memory")));
    }

    @Test
    void unreachableMcpServerShouldFailAtStartup() {
        runner.withPropertyValues("chaos.ai.mcp.clients.crm.url=http://127.0.0.1:1/mcp",
                        "chaos.ai.mcp.clients.crm.tools=query", "chaos.ai.mcp.clients.crm.connect-timeout=1s",
                        "chaos.ai.mcp.clients.crm.request-timeout=2s")
                .run(context -> assertDiagnostic(context.getStartupFailure(), "crm"));
    }

    private static void assertDiagnostic(Throwable failure, String text) {
        assertThat(failure).isNotNull();
        Throwable current = failure;
        while (current != null && !(current instanceof ChaosDiagnosticException)) {
            current = current.getCause();
        }
        assertThat(current).as("startup failure: %s", failure).isNotNull();
        assertThat(((ChaosDiagnosticException) current).getDiagnostic().format()).contains(text);
    }

    @Test
    void redisStoresShouldWinOverInMemoryOnes() {
        webRunner.withBean(RedissonClient.class, () -> Mockito.mock(RedissonClient.class))
                .withPropertyValues(MODEL)
                .withPropertyValues("chaos.ai.mcp.server.enabled=true", "chaos.ai.mcp.server.tools=lookup",
                        "chaos.ai.quota.enabled=true", "chaos.ai.quota.tenant-daily-tokens=1000")
                .run(context -> {
                    assertThat(context).getBean(ToolConfirmationStore.class)
                            .isInstanceOf(RedisToolConfirmationStore.class);
                    assertThat(context).getBean(TokenUsageStore.class).isInstanceOf(RedisTokenUsageStore.class);
                    assertThat(context).getBean(ChatMemory.class).isInstanceOf(RedisChatMemory.class);
                });
    }

    @Test
    void modelsCreatedAtRuntimeShouldShareTheQuota() {
        runner.withPropertyValues("chaos.ai.quota.enabled=true", "chaos.ai.quota.user-daily-tokens=1").run(context -> {
            ChaosAiProperties properties = new ChaosAiProperties();
            ChaosAiProperties.Provider provider = new ChaosAiProperties.Provider();
            provider.setBaseUrl(URI.create("http://127.0.0.1:1/v1"));
            properties.setProviders(Map.of("vendor", provider));
            ChaosAiProperties.Model model = new ChaosAiProperties.Model();
            model.setProvider("vendor");
            model.setModel("m");
            properties.setModels(Map.of("通义千问", model));
            try (ChatModels models = context.getBean(ChatModelsFactory.class).create(properties)) {
                assertThat(models.names()).containsExactly("通义千问");
                assertThat(models.getDefault()).isInstanceOf(QuotaChatModel.class);
            }
        });
    }
}
