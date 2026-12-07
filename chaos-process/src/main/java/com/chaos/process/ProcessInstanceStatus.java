package com.chaos.process;

/**
 * 流程实例状态。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ProcessInstanceStatus {
    /** 运行中。 */
    RUNNING,
    /** 已挂起：任务不能领取、办理、转办，恢复后继续。 */
    SUSPENDED,
    /** 已到达结束节点，到达的节点见 {@link ProcessInstance#endNodeKey()}。 */
    COMPLETED,
    /** 已被发起人撤回或被管理员取消，原因见 {@link ProcessInstance#endReason()}。 */
    CANCELLED;

    /**
     * 是否已结束。
     *
     * @return 完成或取消时返回 {@code true}
     */
    public boolean ended() {
        return this == COMPLETED || this == CANCELLED;
    }
}
