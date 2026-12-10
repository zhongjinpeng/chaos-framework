package com.chaos.ai.memory;

import com.chaos.ai.ChatMessage;

import java.util.List;

/**
 * 截取最近的对话。截取后必须从用户消息开始，否则会出现缺少发起方的工具结果或助手回复，厂商会拒绝请求。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ConversationWindow {

    private ConversationWindow() {
    }

    /**
     * 保留最多 {@code maxMessages} 条，并从第一条用户消息开始。
     */
    public static List<ChatMessage> recent(List<ChatMessage> messages, int maxMessages) {
        int start = Math.max(0, messages.size() - maxMessages);
        while (start < messages.size() && messages.get(start).role() != ChatMessage.Role.USER) {
            start++;
        }
        return messages.subList(start, messages.size());
    }
}
