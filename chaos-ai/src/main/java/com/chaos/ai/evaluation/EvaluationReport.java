package com.chaos.ai.evaluation;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 评测结果。
 *
 * @param name    评测名称，建议使用 {@code PromptTemplate.ref()}
 * @param results 每个用例的结果，顺序与输入一致
 * @author Michael
 * @since 4.4.0
 */
public record EvaluationReport(String name, List<Result> results) {

    public EvaluationReport {
        results = List.copyOf(results);
    }

    /**
     * 通过率，0 到 1。
     */
    public double passRate() {
        return results.isEmpty() ? 0 : (double) results.stream().filter(Result::passed).count() / results.size();
    }

    /**
     * 未通过的用例。
     */
    public List<Result> failures() {
        return results.stream().filter(result -> !result.passed()).toList();
    }

    /**
     * 相对基线变差的用例编号：基线通过而本次未通过。通过率持平也可能有用例互相抵消，发布新版本前应逐条看。
     */
    public List<String> regressionsFrom(EvaluationReport baseline) {
        var passedBefore = baseline.results.stream().filter(Result::passed).map(Result::caseId)
                .collect(Collectors.toSet());
        return failures().stream().map(Result::caseId).filter(passedBefore::contains).toList();
    }

    /**
     * 通过率低于门槛时抛出异常，用于在 CI 中阻断发布。
     *
     * @throws AssertionError 通过率不足，信息包含每个失败用例的原因
     */
    public void requirePassRate(double minimum) {
        if (passRate() < minimum) {
            throw new AssertionError("evaluation '" + name + "' pass rate " + passRate() + " < " + minimum + ": "
                    + failures().stream().map(result -> result.caseId() + " " + result.problems())
                    .collect(Collectors.joining("; ")));
        }
    }

    /**
     * 单个用例的结果。
     *
     * @param caseId   用例编号
     * @param output   模型输出，调用失败时为空串
     * @param problems 未通过的原因，通过时为空
     * @param duration 被测程序耗时
     */
    public record Result(String caseId, String output, List<String> problems, Duration duration) {

        public Result {
            problems = List.copyOf(problems);
        }

        public boolean passed() {
            return problems.isEmpty();
        }
    }
}
