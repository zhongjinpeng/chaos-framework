package com.chaos.ai;

import java.util.concurrent.CompletableFuture;

/**
 * 流式对话的控制句柄。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface ChatStreamHandle {

    /**
     * 取消流并断开连接，之后不再回调监听器。终端用户关闭页面时应调用，避免继续消耗 token。
     */
    void cancel();

    /**
     * 完成信号：正常结束时以完整结果完成，出错时以 {@link AiException} 异常完成，取消时以取消状态完成。
     */
    CompletableFuture<ChatResponse> completion();
}
