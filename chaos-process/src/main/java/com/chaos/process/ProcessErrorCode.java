package com.chaos.process;

import com.chaos.core.exception.ErrorCode;

/**
 * 流程引擎错误码。HTTP 状态由后缀决定：{@code _NOT_FOUND} 404、{@code _FORBIDDEN} 403、{@code _CONFLICT} 409，其余 400。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ProcessErrorCode implements ErrorCode {

    /** 流程定义不存在。 */
    PROCESS_DEFINITION_NOT_FOUND("流程定义不存在"),
    /** 同一编码与版本已注册了不同的定义。 */
    PROCESS_DEFINITION_CONFLICT("流程定义版本已存在且内容不同，请使用新版本号"),
    /** 实例不存在或不属于当前租户。 */
    PROCESS_INSTANCE_NOT_FOUND("流程实例不存在"),
    /** 任务不存在或不属于当前租户。 */
    PROCESS_TASK_NOT_FOUND("任务不存在"),
    /** 同一业务对象已有未结束的流程，或实例状态不允许该操作（已结束、已挂起）。 */
    PROCESS_INSTANCE_CONFLICT("流程当前状态不允许该操作"),
    /** 任务已被他人领取、已办理或版本已变化。 */
    PROCESS_TASK_CONFLICT("任务状态已变化，请刷新后重试"),
    /** 不是任务候选人或办理人。 */
    PROCESS_TASK_FORBIDDEN("无权处理该任务"),
    /** 只有发起人可以撤回。 */
    PROCESS_INSTANCE_FORBIDDEN("只有发起人可以撤回流程"),
    /** 同一请求号已用于不同的操作。 */
    PROCESS_REQUEST_CONFLICT("请求号已被其他操作使用"),
    /** 当前节点不支持该操作事件。 */
    PROCESS_EVENT_INVALID("当前节点不支持该操作"),
    /** 排他网关没有成立的分支，也没有默认分支。 */
    PROCESS_BRANCH_UNMATCHED("流程条件不满足任何分支，请检查流程变量"),
    /** 会签审批人为空。 */
    PROCESS_ASSIGNEE_MISSING("会签节点没有审批人"),
    /** 办理命令写入了节点未允许办理人修改的流程变量。 */
    PROCESS_VARIABLE_NOT_WRITABLE("当前节点不允许修改这些流程变量");

    private final String message;

    ProcessErrorCode(String message) {
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String message() {
        return message;
    }
}
