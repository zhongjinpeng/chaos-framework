package com.chaos.ai.openai;

import static org.assertj.core.api.Assertions.assertThat;

import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.AiToolParam;
import com.chaos.ai.tool.AnnotatedTools;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 私有化部署冒烟测试：OpenAI 兼容适配器对接真实 Ollama（同步、流式、助手工具调用）。
 *
 * <p>需要下载镜像与模型（约 1 GB），默认跳过；设置 {@code CHAOS_IT_OLLAMA=true} 启用，
 * 可用 {@code CHAOS_IT_OLLAMA_IMAGE} 与 {@code CHAOS_IT_OLLAMA_MODEL} 覆盖镜像与模型。
 * 小模型是否发起工具调用不稳定，只断言链路完整。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
@Testcontainers
@EnabledIfEnvironmentVariable(named = "CHAOS_IT_OLLAMA", matches = "true")
class OllamaChatModelIT {

    private static final String IMAGE = env("CHAOS_IT_OLLAMA_IMAGE", "ollama/ollama:0.32.6");
    private static final String MODEL = env("CHAOS_IT_OLLAMA_MODEL", "qwen2.5:1.5b");

    @Container
    private static final GenericContainer<?> OLLAMA = new GenericContainer<>(DockerImageName.parse(IMAGE))
            .withExposedPorts(11434)
            .waitingFor(Wait.forHttp("/api/version").forPort(11434))
            .withStartupTimeout(Duration.ofMinutes(2));

    private static OpenAiCompatibleChatModel model;

    @BeforeAll
    static void pullModel() throws Exception {
        var result = OLLAMA.execInContainer("ollama", "pull", MODEL);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        URI baseUrl = URI.create("http://" + OLLAMA.getHost() + ":" + OLLAMA.getMappedPort(11434) + "/v1");
        model = new OpenAiCompatibleChatModel(OpenAiCompatibleOptions.of("ollama", baseUrl, null, "local", MODEL));
    }

    @AfterAll
    static void close() {
        if (model != null) {
            model.close();
        }
    }

    @Test
    void chatShouldReturnTextAndUsage() {
        ChatResponse response = model.chat(new ChatRequest("只用一个词回答。",
                List.of(ChatMessage.user("天空通常是什么颜色？")), List.of(), 64, Map.of()));

        assertThat(response.text()).isNotBlank();
        assertThat(response.usage().totalTokens()).isPositive();
    }

    @Test
    void streamShouldDeliverDeltasAndComplete() throws Exception {
        List<String> deltas = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        model.stream(new ChatRequest(null, List.of(ChatMessage.user("从 1 数到 5")), List.of(), 64,
                Map.of()), new ChatStreamListener() {
            @Override
            public void onText(String delta) {
                deltas.add(delta);
            }

            @Override
            public void onComplete(ChatResponse response) {
                done.complete(response);
            }

            @Override
            public void onError(AiException error) {
                done.completeExceptionally(error);
            }
        });

        ChatResponse response = done.get(2, TimeUnit.MINUTES);
        assertThat(deltas).isNotEmpty();
        assertThat(String.join("", deltas)).isEqualTo(response.text());
    }

    public static class WeatherTools {

        final List<String> cities = new CopyOnWriteArrayList<>();

        @AiTool(description = "查询指定城市今天的天气")
        public String weather(@AiToolParam(description = "城市名，例如 杭州") String city) {
            cities.add(city);
            return "{\"city\":\"" + city + "\",\"weather\":\"晴\",\"temperature\":18}";
        }
    }

    @Test
    void assistantShouldCompleteToolLoop() {
        WeatherTools tools = new WeatherTools();
        ChatAssistant assistant = ChatAssistant.builder(model).name("it")
                .system("需要天气信息时调用 weather 工具，再根据结果用中文回答。")
                .tools(AnnotatedTools.from(tools)).maxTokens(256).build();

        AssistantReply reply = assistant.chat("s1", "杭州今天天气怎么样？");

        assertThat(reply.text()).isNotBlank();
        assertThat(reply.awaitingConfirmation()).isFalse();
        if (!tools.cities.isEmpty()) {
            assertThat(assistant.history("s1")).anyMatch(message -> message.role() == ChatMessage.Role.TOOL);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }
}
