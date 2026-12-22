package com.chaos.ai.evaluation;

import java.util.List;
import java.util.Objects;

/**
 * 一个评测用例。
 *
 * @param id     用例编号，在同一次评测内唯一
 * @param input  交给被测程序的输入
 * @param checks 对输出的检查，全部通过才算通过
 * @author Michael
 * @since 4.4.0
 */
public record EvaluationCase(String id, String input, List<OutputCheck> checks) {

    public EvaluationCase {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(input, "input");
        checks = List.copyOf(checks);
        if (checks.isEmpty()) {
            throw new IllegalArgumentException("evaluation case '" + id + "' has no checks");
        }
    }

    public static EvaluationCase of(String id, String input, OutputCheck... checks) {
        return new EvaluationCase(id, input, List.of(checks));
    }
}
