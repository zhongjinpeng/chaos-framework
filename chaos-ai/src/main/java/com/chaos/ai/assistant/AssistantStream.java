package com.chaos.ai.assistant;

import java.util.concurrent.CompletableFuture;

/**
 * 流式对话的控制句柄。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface AssistantStream {

    /**
     * 取消：中断当前模型调用，之后不再回调。已执行的工具不会回滚，其结果仍记入历史。
     */
    void cancel();

    /**
     * 完成信号。
     */
    CompletableFuture<AssistantReply> completion();
}
