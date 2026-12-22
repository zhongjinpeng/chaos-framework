package com.chaos.ai.evaluation;

import com.chaos.core.annotation.Beta;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * 用一组固定用例检验提示词或模型的改动，用法见 {@code chaos-ai} 模块文档。
 *
 * <pre>
 * EvaluationReport candidate = Evaluation.run(prompt.ref(), cases,
 *         input -&gt; model.chat(ChatRequest.builder().system(prompt.content()).user(input).build()).text());
 * candidate.requirePassRate(0.95);
 * assertThat(candidate.regressionsFrom(baseline)).isEmpty();
 * </pre>
 *
 * @author Michael
 * @since 4.4.0
 */
@Beta
public final class Evaluation {

    private Evaluation() {
    }

    /**
     * 依次执行全部用例。单个用例抛出异常只记为该用例失败，不中断评测。
     *
     * @param name   评测名称
     * @param cases  用例
     * @param target 被测程序：输入 → 模型输出
     */
    public static EvaluationReport run(String name, List<EvaluationCase> cases, Function<String, String> target) {
        Objects.requireNonNull(target, "target");
        Set<String> ids = new HashSet<>();
        for (EvaluationCase evaluationCase : cases) {
            if (!ids.add(evaluationCase.id())) {
                throw new IllegalArgumentException("duplicate evaluation case id: " + evaluationCase.id());
            }
        }
        List<EvaluationReport.Result> results = new ArrayList<>(cases.size());
        for (EvaluationCase evaluationCase : cases) {
            long start = System.nanoTime();
            String output = "";
            List<String> problems = new ArrayList<>();
            Duration duration;
            try {
                String result = target.apply(evaluationCase.input());
                duration = Duration.ofNanos(System.nanoTime() - start);
                output = result == null ? "" : result;
                for (OutputCheck check : evaluationCase.checks()) {
                    check.check(evaluationCase.input(), output).ifPresent(problems::add);
                }
            } catch (RuntimeException e) {
                duration = Duration.ofNanos(System.nanoTime() - start);
                problems.add("failed: " + e);
            }
            results.add(new EvaluationReport.Result(evaluationCase.id(), output, problems, duration));
        }
        return new EvaluationReport(name, results);
    }
}
