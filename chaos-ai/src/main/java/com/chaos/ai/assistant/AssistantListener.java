package com.chaos.ai.assistant;

import com.chaos.ai.ToolCall;

/**
 * 流式对话监听器。回调在助手的工作线程上按顺序执行，不要阻塞。{@code onComplete} 与 {@code onError} 恰好调用一个，
 * 取消后都不再调用。
 *
 * @author Michael
 * @since 4.1.0
 */
public interface AssistantListener {

    /**
     * 收到一段回复文本。工具调用前后的多次模型回复会连续输出。
     */
    void onText(String delta);

    /**
     * 收到一段推理过程（思考链）增量文本；非推理模型或未开启推理展示时不会触发。默认忽略。
     *
     * @since 4.4.0
     */
    default void onReasoning(String delta) {
    }

    /**
     * 即将执行一个工具（不需要确认的，或用户已确认的）。可用于在界面上提示“正在查询订单…”。
     */
    default void onToolCall(ToolCall call) {
    }

    /**
     * 本轮结束；{@link AssistantReply#awaitingConfirmation()} 为真时表示在等待用户确认。
     */
    void onComplete(AssistantReply reply);

    /**
     * 本轮失败。模型错误为 {@link com.chaos.ai.AiException}。
     */
    void onError(RuntimeException error);
}
