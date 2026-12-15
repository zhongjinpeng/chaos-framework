package com.chaos.process;

/**
 * 流程任务状态。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum ProcessTaskStatus {
    /** 待领取：候选人可领取。 */
    READY,
    /** 已领取 / 已指派：只有办理人可以办理、转办、委派。 */
    CLAIMED,
    /** 已办理。 */
    COMPLETED,
    /** 已取消：流程被撤回或取消，或会签结果已确定。 */
    CANCELLED;

    /**
     * 是否仍待处理。
     *
     * @return 待领取或已领取时返回 {@code true}
     */
    public boolean active() {
        return this == READY || this == CLAIMED;
    }
}
