package com.chaos.ai.assistant;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 按名称查找配置好的助手（{@code chaos.ai.assistants.*}）。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ChatAssistants {

    private final Map<String, ChatAssistant> assistants;

    public ChatAssistants(Map<String, ChatAssistant> assistants) {
        this.assistants = Collections.unmodifiableMap(new LinkedHashMap<>(assistants));
    }

    /**
     * @throws IllegalArgumentException 名称未配置
     */
    public ChatAssistant get(String name) {
        ChatAssistant assistant = assistants.get(name);
        if (assistant == null) {
            throw new IllegalArgumentException("chat assistant '" + name + "' is not configured, available: "
                    + assistants.keySet());
        }
        return assistant;
    }

    public Set<String> names() {
        return assistants.keySet();
    }
}
