package com.chaos.ai;

/**
 * 流式对话监听器。回调在 I/O 线程上按顺序执行，不要阻塞。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface ChatStreamListener {

    /**
     * 收到一段回复文本。
     */
    void onText(String delta);

    /**
     * 收到一段推理过程文本。默认忽略。
     */
    default void onReasoning(String delta) {
    }

    /**
     * 流正常结束，携带汇总后的完整结果（含工具调用与用量）。
     */
    void onComplete(ChatResponse response);

    /**
     * 流异常结束。
     */
    void onError(AiException error);
}
