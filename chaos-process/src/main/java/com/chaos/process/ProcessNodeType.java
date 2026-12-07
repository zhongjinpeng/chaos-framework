package com.chaos.process;

/**
 * 流程节点类型。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ProcessNodeType {
    /** 开始节点，唯一，只有一条事件为 {@code START} 的出线。 */
    START,
    /** 用户任务：单人任务（候选人领取）或会签（{@link MultiInstance}，每个审批人一条任务）。 */
    USER_TASK,
    /** 服务任务：到达时同步调用按名称注册的 {@link ProcessServiceTask}，然后沿唯一出线继续。 */
    SERVICE_TASK,
    /** 排他网关：按出线条件依次求值，第一条成立的生效；无条件的出线为默认分支。 */
    EXCLUSIVE_GATEWAY,
    /** 结束节点，可以有多个（如 approved、rejected），流程结束事件中携带到达的结束节点。 */
    END
}
