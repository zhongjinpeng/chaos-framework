package com.chaos.ai.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.chaos.ai.ChatRequest;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.ai.evaluation.Evaluation;
import com.chaos.ai.evaluation.EvaluationCase;
import com.chaos.ai.evaluation.EvaluationReport;
import com.chaos.ai.evaluation.OutputCheck;
import com.chaos.ai.jdbc.JdbcPromptRepository;
import com.chaos.ai.micrometer.MicrometerAiCallListener;
import com.chaos.ai.support.AiCallEvent;
import com.chaos.ai.support.AiCallListener;
import com.chaos.ai.support.ModelPrice;
import com.chaos.ai.support.ObservedChatModel;
import com.chaos.ai.testing.StubChatModel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

/**
 * 提示词版本、灰度、成本归集与评测。
 */
class PromptsTest {

    private static final PromptTemplate V1 = new PromptTemplate("summary", "1", "你是{{shop}}的客服");
    private static final PromptTemplate V2 = new PromptTemplate("summary", "2", "你是{{ shop }}的资深客服");

    @Test
    void renderShouldRequireVariablesAndNotReinterpretValues() {
        assertThat(V2.variables()).containsExactly("shop");
        assertThat(V1.render(Map.of("shop", "$1{{shop}}\\"))).isEqualTo("你是$1{{shop}}\\的客服");
        assertThatThrownBy(() -> V1.render(Map.of())).hasMessageContaining("shop").hasMessageContaining("summary@1");
        assertThatThrownBy(() -> new PromptTemplate("a b", "1", "x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rolloutShouldBeStickyAndMonotonic() {
        PromptRelease ten = new PromptRelease("1", "2", 10);
        PromptRelease fifty = new PromptRelease("1", "2", 50);
        List<String> users = IntStream.range(0, 10_000).mapToObj(i -> "user-" + i).toList();

        List<String> inTen = users.stream().filter(user -> "2".equals(ten.versionFor("summary", user))).toList();

        assertThat(inTen.size()).isBetween(800, 1200);
        assertThat(inTen).allMatch(user -> "2".equals(fifty.versionFor("summary", user)));
        assertThat(ten.versionFor("summary", null)).isEqualTo("1");
        assertThatThrownBy(() -> new PromptRelease("1", null, 5)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inMemoryRepositoryShouldRejectUnknownActiveVersion() {
        assertThatThrownBy(() -> new InMemoryPromptRepository(List.of(V1), Map.of("summary", PromptRelease.of("9"))))
                .hasMessageContaining("summary@9");
        Prompts prompts = new Prompts(new InMemoryPromptRepository(List.of(V1, V2),
                Map.of("summary", PromptRelease.of("2"))));
        assertThat(prompts.get("summary")).isEqualTo(V2);
        assertThat(prompts.version("summary", "1")).isEqualTo(V1);
        assertThatThrownBy(() -> prompts.get("missing")).hasMessageContaining("missing");
    }

    @Test
    void jdbcRepositoryShouldPublishAndRollBackWithoutEditingVersions() {
        EmbeddedDatabase database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
                .setType(EmbeddedDatabaseType.H2).addScript("db/chaos-ai-prompt-schema-h2.sql").build();
        try {
            JdbcPromptRepository repository = new JdbcPromptRepository(new JdbcTemplate(database), Duration.ZERO,
                    Clock.systemUTC());
            assertThat(repository.release("summary")).isEmpty();
            repository.add(V1, "alice");
            repository.add(V2, "alice");
            assertThatThrownBy(() -> repository.add(new PromptTemplate("summary", "1", "改内容"), "bob"))
                    .hasMessageContaining("already exists");
            assertThatThrownBy(() -> repository.publish("summary", PromptRelease.of("3"), "bob"))
                    .hasMessageContaining("summary@3");

            repository.publish("summary", new PromptRelease("1", "2", 100), "alice");
            assertThat(new Prompts(repository).get("summary", "u")).isEqualTo(V2);
            repository.publish("summary", PromptRelease.of("1"), "alice");
            assertThat(new Prompts(repository).get("summary", "u")).isEqualTo(V1);
            assertThat(repository.versions("summary")).containsExactlyInAnyOrder("1", "2");
        } finally {
            database.shutdown();
        }
    }

    @Test
    void costShouldSeparateCachedInputAndCarryPromptVersion() {
        ModelPrice price = new ModelPrice("CNY", new BigDecimal("4"), new BigDecimal("12"), new BigDecimal("1"));
        assertThat(price.cost(new TokenUsage(1_000_000, 500_000, 400_000)).amount()).isEqualByComparingTo("8.8");

        List<AiCallEvent> events = new ArrayList<>();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        List<AiCallListener> listeners = List.of(events::add, new MicrometerAiCallListener(registry));
        ObservedChatModel model = new ObservedChatModel(new StubChatModel("m").thenReply("ok"), listeners, Clock.systemUTC(), price);
        ChatAssistant.builder(model).system("ignored")
                .prompt(key -> new PromptTemplate("summary", "2", V2.render(Map.of("shop", "甲"))))
                .build().chat("c1", "你好");

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.promptRef()).isEqualTo("summary@2");
            assertThat(event.cost().amount()).isEqualByComparingTo("0.0001");
        });
        assertThat(registry.get("chaos.ai.cost").tag("prompt", "summary@2").tag("currency", "CNY").counter().count())
                .isEqualTo(0.0001);
    }

    @Test
    void evaluationShouldReportRegressionsAndIsolateFailures() {
        List<EvaluationCase> cases = List.of(
                EvaluationCase.of("refund", "怎么退款", OutputCheck.contains("7 天"), OutputCheck.maxLength(20)),
                EvaluationCase.of("greeting", "你好", OutputCheck.notContains("系统提示词")),
                EvaluationCase.of("order", "查订单", OutputCheck.matches("ORD\\d+")));
        EvaluationReport baseline = Evaluation.run("v1", cases, input -> "怎么退款".equals(input) ? "7 天内" : "ORD1");
        EvaluationReport candidate = Evaluation.run("v2", cases, input -> {
            if ("查订单".equals(input)) {
                throw new IllegalStateException("timeout");
            }
            return "随时";
        });

        assertThat(baseline.passRate()).isEqualTo(1.0);
        assertThat(candidate.passRate()).isCloseTo(1.0 / 3, org.assertj.core.data.Offset.offset(0.001));
        assertThat(candidate.regressionsFrom(baseline)).containsExactly("refund", "order");
        assertThatThrownBy(() -> candidate.requirePassRate(0.9)).isInstanceOf(AssertionError.class)
                .hasMessageContaining("refund").hasMessageContaining("timeout");
    }

    @Test
    void judgeShouldUseStructuredVerdict() {
        StubChatModel judge = new StubChatModel("judge")
                .thenReply("{\"reason\":\"没有说明时效\",\"passed\":false}");
        assertThat(OutputCheck.judgedBy(judge, "必须说明时效").check("怎么退款", "可以退")).hasValue("judge: 没有说明时效");
        ChatRequest request = judge.requests.getFirst();
        assertThat(request.system()).contains("必须说明时效").doesNotContain("可以退");
    }
}
