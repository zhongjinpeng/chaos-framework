package com.chaos.ai.memory;

import com.chaos.ai.ChatMessage;

import java.util.List;

/**
 * 对话历史存储。key 由调用方（{@code ChatAssistant}）按租户、用户与会话 ID 组装，存储本身不做权限判断。
 *
 * <p>多实例部署必须使用共享存储（例如 {@code com.chaos.ai.redis.RedisChatMemory}），{@link InMemoryChatMemory}
 * 只适用于单实例开发环境。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public interface ChatMemory {

    /**
     * 按时间顺序返回历史消息，不存在时返回空列表。实现可以只保留最近的一部分。
     */
    List<ChatMessage> load(String key);

    /**
     * 追加消息并刷新过期时间。
     */
    void append(String key, List<ChatMessage> messages);

    /**
     * 删除整段对话。
     */
    void clear(String key);

    /**
     * 原子认领一个等待确认的工具调用，防止并发确认（双击、网关重试、多端操作）重复执行敏感操作。
     *
     * <p>默认实现总是成功，即不提供并发保护；自定义的共享存储应当覆盖本方法与 {@link #releaseToolCall}，
     * 并给认领设置过期时间。</p>
     *
     * @return {@code false} 表示已被其他请求认领，或此前执行后结果没有写入历史
     * @since 4.4.0
     */
    default boolean claimToolCall(String key, String toolCallId) {
        return true;
    }

    /**
     * 释放认领。只在工具没有执行，或执行结果已经写入历史之后调用。
     *
     * @since 4.4.0
     */
    default void releaseToolCall(String key, String toolCallId) {
    }
}
