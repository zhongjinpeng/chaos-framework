package com.chaos.ai;

/**
 * 对话模型端口：业务代码只依赖这个接口，不感知具体厂商。
 *
 * <p>一个实例对应配置里的一个逻辑模型（例如 {@code assistant}），由 {@link ChatModels} 按名称查找。
 * 实现必须线程安全。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public interface ChatModel {

    /**
     * 返回模型描述：逻辑名称、厂商、厂商侧模型 ID 与能力声明。
     */
    ModelInfo info();

    /**
     * 同步对话，阻塞到模型返回完整结果。
     *
     * @throws AiException 调用失败；{@link AiException#retryable()} 指示是否值得重试或切换备用模型
     */
    ChatResponse chat(ChatRequest request);

    /**
     * 流式对话：立即返回，增量内容通过监听器回调。
     *
     * <p>监听器回调在 I/O 线程上按顺序执行，不要在回调里做阻塞操作。
     * {@link ChatStreamListener#onComplete} 与 {@link ChatStreamListener#onError} 恰好调用其中一个且只调用一次；
     * 调用方主动 {@link ChatStreamHandle#cancel()} 后两者都不再调用。</p>
     *
     * @throws AiException 请求在发送前就被拒绝（例如模型不支持流式或工具调用）
     */
    ChatStreamHandle stream(ChatRequest request, ChatStreamListener listener);
}
