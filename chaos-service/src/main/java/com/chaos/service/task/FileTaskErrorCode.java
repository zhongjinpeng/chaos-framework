package com.chaos.service.task;

import com.chaos.core.exception.ErrorCode;

/**
 * 文件任务错误码。
 *
 * @author Michael
 * @since 1.0.0
 */
public enum FileTaskErrorCode implements ErrorCode {

    /**
     * 任务不存在，或不属于当前用户（不区分两者，避免泄露其他用户的任务 ID）。
     */
    FILE_TASK_NOT_FOUND("任务不存在"),

    /**
     * 排队任务已满。
     */
    FILE_TASK_RATE_LIMITED("当前排队任务较多，请稍后再提交"),

    /**
     * 任务尚未成功或没有结果文件。
     */
    FILE_TASK_RESULT_CONFLICT("任务尚未完成或没有可下载的文件");

    private final String message;

    FileTaskErrorCode(String message) {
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
