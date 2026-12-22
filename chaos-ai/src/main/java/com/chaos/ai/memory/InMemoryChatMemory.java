package com.chaos.ai.memory;

import com.chaos.ai.ChatMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 进程内对话历史，只适用于单实例开发环境：多实例时同一会话的请求落到不同实例会丢失上下文，重启后清空。
 * 超过 {@code maxConversations} 时淘汰最久未使用的会话。
 *
 * @author Michael
 * @since 4.1.0
 */
public final class InMemoryChatMemory implements ChatMemory {

    private final int maxConversations;
    private final int maxMessages;
    private final Duration ttl;
    private final Clock clock;
    private final LinkedHashMap<String, Entry> conversations = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<ClaimKey, Instant> claims = new HashMap<>();

    /**
     * @param maxConversations 最多保留的会话数
     * @param maxMessages      每个会话最多保留的消息数
     * @param ttl              会话最后一次写入后的存活时间
     * @param clock            时钟
     */
    public InMemoryChatMemory(int maxConversations, int maxMessages, Duration ttl, Clock clock) {
        if (maxConversations <= 0 || maxMessages <= 0) {
            throw new IllegalArgumentException("maxConversations and maxMessages must be positive");
        }
        this.maxConversations = maxConversations;
        this.maxMessages = maxMessages;
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public InMemoryChatMemory() {
        this(10_000, 200, Duration.ofDays(1), Clock.systemUTC());
    }

    @Override
    public synchronized List<ChatMessage> load(String key) {
        Entry entry = conversations.get(key);
        if (entry == null) {
            return List.of();
        }
        if (!clock.instant().isBefore(entry.expiresAt)) {
            conversations.remove(key);
            return List.of();
        }
        return List.copyOf(entry.messages);
    }

    @Override
    public synchronized void append(String key, List<ChatMessage> messages) {
        Instant now = clock.instant();
        Entry entry = conversations.get(key);
        if (entry == null || !now.isBefore(entry.expiresAt)) {
            entry = new Entry();
            conversations.put(key, entry);
        }
        entry.messages.addAll(messages);
        if (entry.messages.size() > maxMessages) {
            entry.messages.subList(0, entry.messages.size() - maxMessages).clear();
        }
        entry.expiresAt = now.plus(ttl);
        evict(now);
    }

    @Override
    public synchronized void clear(String key) {
        conversations.remove(key);
    }

    @Override
    public synchronized boolean claimToolCall(String key, String toolCallId) {
        Instant now = clock.instant();
        claims.values().removeIf(expiresAt -> !now.isBefore(expiresAt));
        return claims.putIfAbsent(new ClaimKey(key, toolCallId), now.plus(ttl)) == null;
    }

    @Override
    public synchronized void releaseToolCall(String key, String toolCallId) {
        claims.remove(new ClaimKey(key, toolCallId));
    }

    private void evict(Instant now) {
        Iterator<Map.Entry<String, Entry>> iterator = conversations.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, Entry> next = iterator.next();
            if (conversations.size() > maxConversations || !now.isBefore(next.getValue().expiresAt)) {
                iterator.remove();
            }
        }
    }

    private record ClaimKey(String conversation, String toolCallId) {
    }

    private static final class Entry {
        private final List<ChatMessage> messages = new ArrayList<>();
        private Instant expiresAt;
    }
}
