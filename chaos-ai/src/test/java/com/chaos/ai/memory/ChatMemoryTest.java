package com.chaos.ai.memory;

import com.chaos.ai.ChatMessage;
import com.chaos.ai.ProviderPayload;
import com.chaos.ai.ToolCall;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatMemoryTest {

    private static final ChatMessage ASSISTANT_WITH_TOOLS = ChatMessage.assistant("查一下",
            List.of(new ToolCall("c1", "order", "{\"orderNo\":\"1\"}")), new ProviderPayload("anthropic.message.v1", "{}"));

    @Test
    void jsonShouldRoundTripEveryField() {
        for (ChatMessage message : List.of(ChatMessage.user("你好"), ASSISTANT_WITH_TOOLS,
                ChatMessage.toolResult("c1", "{\"status\":\"ok\"}"), ChatMessage.assistant("好的"))) {
            assertThat(ChatMessageJson.decode(ChatMessageJson.encode(message))).isEqualTo(message);
        }
    }

    @Test
    void windowShouldStartAtUserMessage() {
        List<ChatMessage> messages = List.of(ChatMessage.user("1"), ASSISTANT_WITH_TOOLS,
                ChatMessage.toolResult("c1", "x"), ChatMessage.assistant("a"), ChatMessage.user("2"),
                ChatMessage.assistant("b"));

        assertThat(ConversationWindow.recent(messages, 4)).containsExactly(ChatMessage.user("2"),
                ChatMessage.assistant("b"));
        assertThat(ConversationWindow.recent(messages, 10)).hasSize(6);
    }

    @Test
    void inMemoryShouldTrimExpireAndEvict() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC);
        InMemoryChatMemory memory = new InMemoryChatMemory(2, 3, Duration.ofHours(1), clock);

        memory.append("a", List.of(ChatMessage.user("1"), ChatMessage.assistant("2")));
        memory.append("a", List.of(ChatMessage.user("3"), ChatMessage.assistant("4")));
        assertThat(memory.load("a")).extracting(ChatMessage::content).containsExactly("2", "3", "4");

        memory.append("b", List.of(ChatMessage.user("b")));
        memory.load("a");
        memory.append("c", List.of(ChatMessage.user("c")));
        assertThat(memory.load("b")).isEmpty();
        assertThat(memory.load("a")).isNotEmpty();

        InMemoryChatMemory expiring = new InMemoryChatMemory(10, 10, Duration.ZERO, clock);
        expiring.append("x", List.of(ChatMessage.user("1")));
        assertThat(expiring.load("x")).isEmpty();

        memory.clear("a");
        assertThat(memory.load("a")).isEmpty();
    }
}
