package com.chaos.service.task;

/**
 * 文件任务状态。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum FileTaskStatus {

    /**
     * 已提交，等待执行。
     */
    PENDING,

    /**
     * 执行中。
     */
    RUNNING,

    /**
     * 执行成功；有结果文件时可下载。
     */
    SUCCEEDED,

    /**
     * 执行失败，{@code message} 为可展示给用户的原因。
     */
    FAILED
}
