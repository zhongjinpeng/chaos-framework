package com.chaos.process.saga;

import java.util.List;

/**
 * Saga 编排执行结果快照。
 *
 * @param completed 正向流程是否全部成功完成
 * @param executedSteps 已成功执行的步骤名称列表（按正向执行顺序）
 * @param compensatedSteps 已完成逆向补偿的步骤名称列表（按逆向补偿顺序）
 * @param failure 正向执行失败的根因异常（成功时为 {@code null}）
 * @param compensationFailures 逆向补偿阶段发生的异常列表（全部补偿成功时为空列表）
 * @author Michael
 * @since 1.0.0
 */
public record SagaExecutionResult(
        boolean completed,
        List<String> executedSteps,
        List<String> compensatedSteps,
        RuntimeException failure,
        List<RuntimeException> compensationFailures
) {

    /**
     * 规范化不可变集合。
     */
    public SagaExecutionResult {
        executedSteps = executedSteps == null ? List.of() : List.copyOf(executedSteps);
        compensatedSteps = compensatedSteps == null ? List.of() : List.copyOf(compensatedSteps);
        compensationFailures = compensationFailures == null ? List.of() : List.copyOf(compensationFailures);
    }

    /**
     * 是否在失败后完成了无异常的完整逆向补偿。
     *
     * @return 正向失败且所有已执行步骤均补偿成功时返回 {@code true}
     */
    public boolean isCleanlyCompensated() {
        return !completed && compensationFailures.isEmpty();
    }
}
