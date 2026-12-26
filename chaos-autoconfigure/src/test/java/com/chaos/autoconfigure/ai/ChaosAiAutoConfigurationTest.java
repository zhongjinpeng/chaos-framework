package com.chaos.autoconfigure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatModels;
import com.chaos.ai.anthropic.AnthropicChatModel;
import com.chaos.ai.assistant.ChatAssistants;
import com.chaos.ai.audit.AuditAiCallListener;
import com.chaos.ai.memory.InMemoryChatMemory;
import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.ToolRegistry;
import com.chaos.ai.micrometer.MicrometerAiCallListener;
import com.chaos.ai.support.FallbackChatModel;
import com.chaos.ai.support.InMemoryTokenUsageStore;
import com.chaos.ai.support.MaskingChatModel;
import com.chaos.ai.support.ObservedChatModel;
import com.chaos.ai.support.QuotaChatModel;
import com.chaos.ai.support.TokenQuota;
import com.chaos.ai.support.TokenQuotaLimits;
import com.chaos.ai.support.TokenUsageStore;
import com.chaos.audit.AuditEventPublisher;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ChaosAiAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChaosAiAutoConfiguration.class));

    @Test
    void shouldRegisterEmptyRegistryWithoutModels() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ChatModels.class);
            assertThat(context.getBean(ChatModels.class).names()).isEmpty();
        });
    }

    @Test
    void shouldRegisterConfiguredModels() {
        contextRunner.withPropertyValues(
                        "chaos.ai.default-model=assistant",
                        "chaos.ai.providers.qwen.base-url=https://dashscope.aliyuncs.com/compatible-mode/v1",
                        "chaos.ai.providers.qwen.api-key=sk-x",
                        "chaos.ai.providers.local.base-url=http://vllm.internal:8000/v1",
                        "chaos.ai.models.assistant.provider=qwen",
                        "chaos.ai.models.assistant.model=qwen-max",
                        "chaos.ai.models.sensitive.provider=local",
                        "chaos.ai.models.sensitive.model=qwen3-32b",
                        "chaos.ai.models.sensitive.tools=false",
                        "chaos.ai.models.sensitive.context-window=32768")
                .run(context -> {
                    ChatModels models = context.getBean(ChatModels.class);
                    assertThat(models.names()).containsExactly("assistant", "sensitive");
                    assertThat(models.getDefault().info().modelId()).isEqualTo("qwen-max");
                    ChatModel sensitive = models.get("sensitive");
                    assertThat(sensitive.info().provider()).isEqualTo("local");
                    assertThat(sensitive.info().capabilities().tools()).isFalse();
                    assertThat(sensitive.info().capabilities().contextWindow()).isEqualTo(32768);
                });
    }

    @Test
    void shouldFailOnUnknownProvider() {
        contextRunner.withPropertyValues(
                        "chaos.ai.models.assistant.provider=missing",
                        "chaos.ai.models.assistant.model=qwen-max")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .isInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("chaos.ai.models.assistant.provider=missing");
                });
    }

    @Test
    void shouldFailOnIncompleteConfiguration() {
        contextRunner.withPropertyValues(
                        "chaos.ai.providers.qwen.api-key=sk-x",
                        "chaos.ai.models.assistant.provider=qwen",
                        "chaos.ai.models.assistant.model=qwen-max")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("base-url"));
        contextRunner.withPropertyValues(
                        "chaos.ai.providers.qwen.base-url=https://example.com/v1",
                        "chaos.ai.models.assistant.provider=qwen")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("chaos.ai.models.assistant.model"));
        contextRunner.withPropertyValues(
                        "chaos.ai.models.assistant.model=qwen-max")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("chaos.ai.models.assistant.provider"));
        contextRunner.withPropertyValues(
                        "chaos.ai.default-model=missing",
                        "chaos.ai.providers.qwen.base-url=https://example.com/v1",
                        "chaos.ai.models.assistant.provider=qwen",
                        "chaos.ai.models.assistant.model=qwen-max")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("chaos.ai.default-model=missing"));
    }

    @Test
    void shouldRejectPlaintextApiKeyToPublicHostInProduction() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.ai.providers.cloud.base-url=http://api.example.com/v1",
                        "chaos.ai.providers.cloud.api-key=sk-x")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("chaos.ai.providers.cloud");
                });
    }

    @Test
    void shouldAllowHttpsAndInternalHostsInProduction() {
        contextRunner.withPropertyValues(
                        "chaos.production-safety.production-mode=true",
                        "chaos.ai.providers.cloud.base-url=https://api.example.com/v1",
                        "chaos.ai.providers.cloud.api-key=sk-x",
                        "chaos.ai.providers.local.base-url=http://vllm:8000/v1",
                        "chaos.ai.providers.local.api-key=token",
                        "chaos.ai.providers.ollama.base-url=http://10.0.3.7:11434/v1",
                        "chaos.ai.providers.ollama.api-key=token",
                        "chaos.ai.providers.open.base-url=http://api.example.com/v1")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void shouldClassifyInternalHosts() {
        assertThat(ChaosAiAutoConfiguration.isInternalHost("localhost")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("127.0.0.1")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("192.168.1.5")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("172.20.0.1")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("[::1]")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("vllm")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("vllm.ai.svc.cluster.local")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("gpu.internal")).isTrue();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("8.8.8.8")).isFalse();
        assertThat(ChaosAiAutoConfiguration.isInternalHost("api.deepseek.com")).isFalse();
        assertThat(ChaosAiAutoConfiguration.isInternalHost(null)).isFalse();
    }

    private static final String[] TWO_MODELS = {
            "chaos.ai.providers.qwen.base-url=https://dashscope.aliyuncs.com/compatible-mode/v1",
            "chaos.ai.providers.qwen.api-key=sk-x",
            "chaos.ai.providers.local.base-url=http://vllm:8000/v1",
            "chaos.ai.models.assistant.provider=qwen",
            "chaos.ai.models.assistant.model=qwen-max",
            "chaos.ai.models.backup.provider=local",
            "chaos.ai.models.backup.model=qwen3-32b"
    };

    @Test
    void shouldRegisterClaudeModel() {
        contextRunner.withPropertyValues(
                        "chaos.ai.providers.claude.type=anthropic",
                        "chaos.ai.providers.claude.api-key=sk-ant-x",
                        "chaos.ai.models.assistant.provider=claude",
                        "chaos.ai.models.assistant.model=claude-opus-5-5")
                .run(context -> {
                    ChatModel model = context.getBean(ChatModels.class).getDefault();
                    assertThat(model).isInstanceOf(AnthropicChatModel.class);
                    assertThat(model.info().modelId()).isEqualTo("claude-opus-5-5");
                    assertThat(model.info().provider()).isEqualTo("claude");
                });
    }

    @Test
    void shouldRequireApiKeyForClaude() {
        contextRunner.withPropertyValues(
                        "chaos.ai.providers.claude.type=anthropic",
                        "chaos.ai.models.assistant.provider=claude",
                        "chaos.ai.models.assistant.model=claude-opus-5-5")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .isInstanceOf(ChaosDiagnosticException.class)
                        .hasMessageContaining("chaos.ai.providers.claude.api-key"));
    }

    @Test
    void shouldWrapModelsWithFallbacks() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.models.assistant.fallbacks=backup")
                .run(context -> {
                    ChatModels models = context.getBean(ChatModels.class);
                    assertThat(models.get("assistant")).isInstanceOf(FallbackChatModel.class);
                    assertThat(models.get("assistant").info().name()).isEqualTo("assistant");
                    assertThat(models.get("backup")).isNotInstanceOf(FallbackChatModel.class);
                });
    }

    @Test
    void shouldRejectInvalidFallbacks() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.models.assistant.fallbacks=missing")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("fallbacks 引用了不存在的模型 missing"));
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.models.assistant.fallbacks=assistant")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("重复或指向自身"));
    }

    @Test
    void shouldApplyMaskingOnlyToConfiguredModels() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.models.assistant.mask-input=true",
                        "chaos.ai.masking.rules[0].name=plate",
                        "chaos.ai.masking.rules[0].pattern=[京沪][A-Z][0-9A-Z]{5}")
                .run(context -> {
                    ChatModels models = context.getBean(ChatModels.class);
                    assertThat(models.get("assistant")).isInstanceOf(MaskingChatModel.class);
                    assertThat(models.get("backup")).isNotInstanceOf(MaskingChatModel.class);
                });
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.models.assistant.mask-input=true",
                        "chaos.ai.masking.rules[0].name=broken",
                        "chaos.ai.masking.rules[0].pattern=([a-z")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("broken"));
    }

    @Test
    void shouldEnableQuotaWithInMemoryStoreOutsideProduction() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.quota.enabled=true", "chaos.ai.quota.tenant-daily-tokens=100000")
                .run(context -> {
                    assertThat(context).hasSingleBean(TokenQuota.class);
                    assertThat(context.getBean(TokenUsageStore.class)).isInstanceOf(InMemoryTokenUsageStore.class);
                    assertThat(context.getBean(ChatModels.class).get("assistant")).isInstanceOf(QuotaChatModel.class);
                });
        contextRunner.withPropertyValues(TWO_MODELS)
                .run(context -> assertThat(context).doesNotHaveBean(TokenQuota.class));
    }

    @Test
    void customLimitsShouldReplaceTheConfiguredOnes() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.quota.enabled=true")
                .withBean(TokenQuotaLimits.class, () -> tenant -> new TokenQuotaLimits.Limits(
                        "vip".equals(tenant) ? 900L : 100L, null))
                .run(context -> {
                    TokenQuota quota = context.getBean(TokenQuota.class);
                    assertThat(quota.usage("vip", "u").tenantLimit()).isEqualTo(900L);
                    assertThat(quota.usage("other", "u").tenantLimit()).isEqualTo(100L);
                });
    }

    @Test
    void shouldRejectQuotaWithoutLimits() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.quota.enabled=true")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("没有设置任何上限"));
    }

    @Test
    void shouldRejectInMemoryQuotaStoreInProduction() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.ai.quota.enabled=true", "chaos.ai.quota.user-daily-tokens=1000")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("in-memory-token-usage-store");
                });
    }

    @Test
    void shouldRegisterMetricsAndAuditListeners() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(AuditEventPublisher.class, () -> event -> { })
                .withPropertyValues("chaos.ai.audit.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(MicrometerAiCallListener.class);
                    assertThat(context).hasSingleBean(AuditAiCallListener.class);
                    assertThat(context.getBean(ChatModels.class).get("assistant"))
                            .isInstanceOf(ObservedChatModel.class);
                });
        contextRunner.withPropertyValues(TWO_MODELS)
                .withBean(AuditEventPublisher.class, () -> event -> { })
                .run(context -> assertThat(context).doesNotHaveBean(AuditAiCallListener.class));
    }

    public static class OrderTools {

        @AiTool(description = "查询订单")
        public String order(String orderNo) {
            return "{}";
        }

        @AiTool(name = "cancel_order", description = "取消订单", confirm = true)
        public void cancel(String orderNo) {
        }
    }

    @Test
    void shouldRegisterAssistantsWithScannedTools() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withBean(OrderTools.class)
                .withPropertyValues("chaos.ai.assistants.support.system-prompt=你是客服",
                        "chaos.ai.assistants.support.tools=order,cancel_order",
                        "chaos.ai.assistants.writer.model=backup", "chaos.ai.default-model=assistant")
                .run(context -> {
                    assertThat(context).hasSingleBean(InMemoryChatMemory.class);
                    assertThat(context.getBean(ToolRegistry.class).all()).hasSize(2);
                    ChatAssistants assistants = context.getBean(ChatAssistants.class);
                    assertThat(assistants.names()).containsExactly("support", "writer");
                    assertThat(assistants.get("support").toolSpecs()).extracting(spec -> spec.name())
                            .containsExactly("order", "cancel_order");
                    assertThat(assistants.get("writer").toolSpecs()).isEmpty();
                });
    }

    @Test
    void shouldFailOnUnknownAssistantToolOrModel() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.assistants.support.tools=missing", "chaos.ai.default-model=assistant")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).isInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("chaos.ai.assistants.support.tools")
                            .hasMessageContaining("'missing'");
                });
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.ai.assistants.support.model=missing")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .isInstanceOf(ChaosDiagnosticException.class)
                            .hasMessageContaining("chaos.ai.assistants.support.model=missing");
                });
    }

    @Test
    void shouldRejectInMemoryChatMemoryInProductionOnlyWithAssistants() {
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.production-safety.production-mode=true")
                .run(context -> assertThat(context).hasNotFailed());
        contextRunner.withPropertyValues(TWO_MODELS)
                .withPropertyValues("chaos.production-safety.production-mode=true",
                        "chaos.ai.assistants.support.model=assistant")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("in-memory-chat-memory");
                });
    }
}
