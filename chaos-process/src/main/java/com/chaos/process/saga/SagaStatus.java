package com.chaos.process.saga;

/**
 * 持久化 Saga 实例状态。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum SagaStatus {

    /**
     * 正向执行中。进程在此状态崩溃后，由恢复任务接管并补偿。
     */
    RUNNING,

    /**
     * 正向全部成功，终态。
     */
    COMPLETED,

    /**
     * 补偿中。进程在此状态崩溃后，由恢复任务继续补偿。
     */
    COMPENSATING,

    /**
     * 全部补偿成功，终态。
     */
    COMPENSATED,

    /**
     * 有步骤补偿失败。恢复任务按 {@code max-attempts} 重试，超过后需要人工处理。
     */
    COMPENSATION_FAILED;

    /**
     * 是否为终态（不再被恢复任务处理）。
     *
     * @return 完成或补偿成功时返回 {@code true}
     */
    public boolean terminal() {
        return this == COMPLETED || this == COMPENSATED;
    }
}
