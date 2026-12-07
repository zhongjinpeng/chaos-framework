package com.chaos.process;

import com.chaos.core.annotation.Beta;

/**
 * 会签配置：节点激活时为每个审批人各创建一条任务，按通过规则汇总结果。
 *
 * <p>审批人取自流程变量 {@code assigneesVariable}（字符串集合，通常由发起人选择），为空时取节点的候选用户。
 * 每个审批人完成任务时只能使用 {@code passEvent} 或 {@code rejectEvent}；结果确定后其余未完成的任务自动取消，
 * 节点沿结果事件对应的出线继续。</p>
 *
 * @param assigneesVariable 审批人列表所在的流程变量；为 {@code null} 时使用节点候选用户
 * @param rule 通过规则
 * @param passRatio {@link CompletionRule#RATIO} 的通过比例（0–1），其他规则忽略
 * @param passEvent 通过事件，如 {@code approve}
 * @param rejectEvent 驳回事件，如 {@code reject}
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record MultiInstance(
        String assigneesVariable,
        CompletionRule rule,
        double passRatio,
        String passEvent,
        String rejectEvent) {

    /**
     * 会签通过规则。
     */
    public enum CompletionRule {
        /** 会签：全部通过才通过，任一驳回即驳回。 */
        ALL,
        /** 或签：第一个处理人的结果即为节点结果。 */
        ANY,
        /** 比例：通过人数达到比例即通过，剩余人数已无法达到比例即驳回。 */
        RATIO
    }

    /**
     * 校验配置。
     */
    public MultiInstance {
        if (rule == null) {
            throw new IllegalArgumentException("Multi-instance rule must not be null");
        }
        if (rule == CompletionRule.RATIO && (passRatio <= 0 || passRatio > 1)) {
            throw new IllegalArgumentException("Multi-instance passRatio must be in (0, 1]");
        }
        if (passEvent == null || passEvent.isBlank() || rejectEvent == null || rejectEvent.isBlank()
                || passEvent.equals(rejectEvent)) {
            throw new IllegalArgumentException("Multi-instance passEvent and rejectEvent must be distinct and not blank");
        }
    }

    /**
     * 会签（全部通过）。
     *
     * @param assigneesVariable 审批人变量
     * @param passEvent 通过事件
     * @param rejectEvent 驳回事件
     * @return 配置
     */
    public static MultiInstance all(String assigneesVariable, String passEvent, String rejectEvent) {
        return new MultiInstance(assigneesVariable, CompletionRule.ALL, 1, passEvent, rejectEvent);
    }

    /**
     * 或签（任一人处理即决定）。
     *
     * @param assigneesVariable 审批人变量
     * @param passEvent 通过事件
     * @param rejectEvent 驳回事件
     * @return 配置
     */
    public static MultiInstance any(String assigneesVariable, String passEvent, String rejectEvent) {
        return new MultiInstance(assigneesVariable, CompletionRule.ANY, 1, passEvent, rejectEvent);
    }

    /**
     * 按比例通过。
     *
     * @param assigneesVariable 审批人变量
     * @param passRatio 通过比例
     * @param passEvent 通过事件
     * @param rejectEvent 驳回事件
     * @return 配置
     */
    public static MultiInstance ratio(String assigneesVariable, double passRatio, String passEvent, String rejectEvent) {
        return new MultiInstance(assigneesVariable, CompletionRule.RATIO, passRatio, passEvent, rejectEvent);
    }
}
