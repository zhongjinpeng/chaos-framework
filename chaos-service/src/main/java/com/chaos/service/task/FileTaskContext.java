package com.chaos.service.task;

import com.chaos.core.annotation.Beta;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 文件任务执行上下文。
 *
 * @author Michael
 * @since 1.0.0
 */
@Beta
public interface FileTaskContext {

    /**
     * 任务 ID。
     *
     * @return 任务 ID
     */
    String taskId();

    /**
     * 导入任务的上传文件；导出任务调用时抛出 {@link IllegalStateException}。
     *
     * @return 上传文件内容
     */
    InputStream input();

    /**
     * 结果文件输出（导出文件或导入错误报告）。不写入任何内容时任务没有结果文件。
     *
     * @return 结果文件输出流，由框架关闭
     */
    OutputStream output();

    /**
     * 上报进度。长任务应定期调用：进度更新同时刷新任务的最近更新时间，长时间不更新的任务在服务重启后会被判为中断。
     *
     * @param percent 0–100
     */
    void progress(int percent);

    /**
     * 设置结果说明，如“成功 120 行，失败 3 行”。
     *
     * @param message 说明
     */
    void message(String message);
}
