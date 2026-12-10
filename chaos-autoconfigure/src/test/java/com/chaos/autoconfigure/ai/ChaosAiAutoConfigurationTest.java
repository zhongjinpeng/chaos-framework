package com.chaos.autoconfigure.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatModels;
import com.chaos.core.diagnostic.ChaosDiagnosticException;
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
}
