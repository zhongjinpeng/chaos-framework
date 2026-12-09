package com.chaos.process;

import java.util.Map;

/**
 * 办理任务命令。
 *
 * @param tenantId 租户
 * @param taskId 任务
 * @param event 办理操作，对应节点出线事件（会签节点只能是通过或驳回事件）
 * @param operatorId 办理人，必须是任务当前办理人
 * @param comment 办理意见
 * @param expectedVersion 期望的任务版本，防止基于过期页面办理
 * @param requestId 幂等请求号；重复提交同一命令返回首次结果
 * @param variables 写入流程变量（覆盖同名变量），供后续网关条件使用；只能包含节点
 *        {@link ProcessNode#withWritableVariables(java.util.Set) 允许写入} 的变量，否则整个办理被拒绝
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTaskCompletionCommand(
        String tenantId,
        String taskId,
        String event,
        String operatorId,
        String comment,
        long expectedVersion,
        String requestId,
        Map<String, Object> variables) {

    /**
     * 创建不写入变量的办理命令。
     *
     * @param tenantId 租户
     * @param taskId 任务
     * @param event 办理操作
     * @param operatorId 办理人
     * @param comment 办理意见
     * @param expectedVersion 期望版本
     * @param requestId 幂等请求号
     */
    public ProcessTaskCompletionCommand(String tenantId, String taskId, String event, String operatorId, String comment,
            long expectedVersion, String requestId) {
        this(tenantId, taskId, event, operatorId, comment, expectedVersion, requestId, Map.of());
    }

    /**
     * 复制变量。
     */
    public ProcessTaskCompletionCommand {
        variables = variables == null ? Map.of() : Map.copyOf(variables);
    }
}
