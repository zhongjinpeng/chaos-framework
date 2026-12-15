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
}
