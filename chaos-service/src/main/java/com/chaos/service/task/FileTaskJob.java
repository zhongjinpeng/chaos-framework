package com.chaos.service.task;

import com.chaos.core.annotation.Beta;

/**
 * 文件任务的业务逻辑。
 *
 * <p>抛出 {@code BizException} 时任务失败原因为其消息（可展示给用户）；其他异常记录 ERROR 日志，失败原因为通用提示。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
@FunctionalInterface
public interface FileTaskJob {

    /**
     * 执行任务。
     *
     * @param context 任务上下文：读取上传文件、写结果文件、上报进度
     * @throws Exception 任务失败
     */
    void run(FileTaskContext context) throws Exception;
}
