package com.chaos.ai.assistant;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ToolCall;
import com.chaos.ai.memory.InMemoryChatMemory;
import com.chaos.ai.testing.StubChatModel;
import com.chaos.ai.tool.AiTool;
import com.chaos.ai.tool.AnnotatedTools;
import com.chaos.core.context.RequestContext;
import com.chaos.core.exception.BizException;
import com.chaos.core.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatAssistantTest {

    public static class Tools {

        final List<String> calls = new CopyOnWriteArrayList<>();

        @AiTool(description = "查询订单")
        public String order(String orderNo) {
            calls.add("order:" + orderNo + ":" + RequestContext.userId());
            return "{\"status\":\"SHIPPED\"}";
        }

        @AiTool(description = "取消订单", confirm = true)
        public String cancel(String orderNo) {
            calls.add("cancel:" + orderNo);
            return "{\"cancelled\":true}";
        }

        @AiTool(description = "业务失败")
        public String refund(String orderNo) {
            throw new BizException(new ErrorCode() {
                @Override
                public String code() {
                    return "ORDER_NOT_REFUNDABLE";
                }

                @Override
                public String message() {
                    return "订单已超过退款期限";
                }
            });
        }

        @AiTool(description = "系统失败")
        public String crash() {
            throw new IllegalStateException("db password=secret");
        }
    }

    private final Tools tools = new Tools();
    private final InMemoryChatMemory memory = new InMemoryChatMemory();

    @AfterEach
    void clearContext() {
        RequestContext.clear();
    }

    private ChatAssistant assistant(StubChatModel model) {
        return ChatAssistant.builder(model).name("support").system("你是客服").memory(memory)
                .tools(AnnotatedTools.from(tools)).maxToolRounds(3).build();
    }

    @Test
    void shouldRunToolsAndRememberConversation() {
        RequestContext.setUserId("u1");
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "order", "{\"orderNo\":\"1001\"}"))
                .thenReply("订单已发货")
                .thenReply("不客气");
        ChatAssistant assistant = assistant(model);

        AssistantReply reply = assistant.chat("s1", "订单 1001 到哪了");
        assertThat(reply.text()).isEqualTo("订单已发货");
        assertThat(reply.usage().totalTokens()).isEqualTo(30);
        assertThat(reply.awaitingConfirmation()).isFalse();
        assertThat(tools.calls).containsExactly("order:1001:u1");

        ChatRequest second = model.requests.get(1);
        assertThat(second.system()).isEqualTo("你是客服");
        assertThat(second.tools()).extracting(spec -> spec.name()).contains("order", "cancel");
        assertThat(second.messages()).extracting(ChatMessage::role).containsExactly(
                ChatMessage.Role.USER, ChatMessage.Role.ASSISTANT, ChatMessage.Role.TOOL);

        assistant.chat("s1", "谢谢");
        assertThat(model.requests.get(2).messages()).hasSize(5);
        assertThat(assistant.history("s1")).hasSize(6);
    }

    @Test
    void conversationsShouldBeIsolatedPerUser() {
        StubChatModel model = new StubChatModel("m").thenReply("a").thenReply("b");
        ChatAssistant assistant = assistant(model);
        RequestContext.setUserId("alice");
        assistant.chat("s1", "我的秘密");

        RequestContext.setUserId("bob");
        assertThat(assistant.history("s1")).isEmpty();
        assistant.chat("s1", "你好");
        assertThat(model.requests.get(1).messages()).hasSize(1);
    }

    @Test
    void confirmableToolsShouldPauseUntilConfirmed() {
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("要取消订单 1001 吗？", new ToolCall("c1", "cancel", "{\"orderNo\":\"1001\"}"),
                        new ToolCall("c2", "order", "{\"orderNo\":\"1001\"}"))
                .thenReply("已取消");
        ChatAssistant assistant = assistant(model);

        AssistantReply paused = assistant.chat("s1", "取消订单 1001");
        assertThat(paused.awaitingConfirmation()).isTrue();
        assertThat(paused.text()).isEqualTo("要取消订单 1001 吗？");
        assertThat(paused.pendingToolCalls()).singleElement().satisfies(pending -> {
            assertThat(pending.id()).isEqualTo("c1");
            assertThat(pending.description()).isEqualTo("取消订单");
        });
        assertThat(tools.calls).containsExactly("order:1001:");
        assertThat(assistant.pending("s1")).hasSize(1);

        AssistantReply done = assistant.confirm("s1", Set.of("c1"));
        assertThat(done.text()).isEqualTo("已取消");
        assertThat(tools.calls).contains("cancel:1001");
        assertThat(assistant.pending("s1")).isEmpty();
        assertThatThrownBy(() -> assistant.confirm("s1", Set.of("c1"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void declinedOrIgnoredConfirmationShouldNotRunTool() {
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "cancel", "{\"orderNo\":\"1\"}"))
                .thenReply("好的，不取消")
                .thenToolCalls("", new ToolCall("c2", "cancel", "{\"orderNo\":\"2\"}"))
                .thenReply("换个话题");
        ChatAssistant assistant = assistant(model);

        assistant.chat("s1", "取消 1");
        assistant.confirm("s1", Set.of());
        assertThat(lastToolResult(model)).isEqualTo(ChatAssistant.DECLINED);

        assistant.chat("s1", "取消 2");
        assistant.chat("s1", "算了，查别的");
        List<ChatMessage> sent = model.requests.getLast().messages();
        assertThat(sent.get(sent.size() - 2).content()).isEqualTo(ChatAssistant.NOT_CONFIRMED);
        assertThat(sent.getLast().content()).isEqualTo("算了，查别的");
        assertThat(tools.calls).isEmpty();
    }

    @Test
    void toolErrorsShouldBeReportedToModelWithoutLeakingInternals() {
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "refund", "{\"orderNo\":\"1\"}"),
                        new ToolCall("c2", "crash", "{}"),
                        new ToolCall("c3", "missing", "{}"),
                        new ToolCall("c4", "order", "{}"))
                .thenReply("抱歉");
        assistant(model).chat("s1", "退款");

        List<ChatMessage> results = model.requests.get(1).messages().stream()
                .filter(message -> message.role() == ChatMessage.Role.TOOL).toList();
        assertThat(results).extracting(ChatMessage::content).containsExactly(
                "{\"error\":\"订单已超过退款期限\"}",
                "{\"error\":\"tool execution failed\"}",
                "{\"error\":\"unknown tool 'missing'\"}",
                "{\"error\":\"missing required argument 'orderNo'\"}");
    }

    @Test
    void toolRoundsShouldBeLimited() {
        ToolCall call = new ToolCall("c", "order", "{\"orderNo\":\"1\"}");
        StubChatModel model = new StubChatModel("m").thenToolCalls("", call).thenToolCalls("", call)
                .thenToolCalls("", call);

        AssistantReply reply = assistant(model).chat("s1", "循环");

        assertThat(reply.text()).isEqualTo(ChatAssistant.ROUND_LIMIT_NOTICE);
        assertThat(model.requests).hasSize(3);
    }

    @Test
    void failedTurnWithoutSideEffectsShouldNotBeRemembered() {
        AiException error = new AiException(AiErrorCode.AI_UNAVAILABLE, "p", "down");
        StubChatModel model = new StubChatModel("m").thenFail(error, null)
                .thenToolCalls("", new ToolCall("c1", "order", "{\"orderNo\":\"1\"}")).thenFail(error, null);
        ChatAssistant assistant = assistant(model);

        assertThatThrownBy(() -> assistant.chat("s1", "你好")).isSameAs(error);
        assertThat(assistant.history("s1")).isEmpty();

        assertThatThrownBy(() -> assistant.chat("s1", "查订单")).isSameAs(error);
        assertThat(assistant.history("s1")).extracting(ChatMessage::role).containsExactly(
                ChatMessage.Role.USER, ChatMessage.Role.ASSISTANT, ChatMessage.Role.TOOL);
    }

    @Test
    void streamShouldForwardTextToolCallsAndContext() {
        RequestContext.setUserId("u1");
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "order", "{\"orderNo\":\"9\"}"))
                .thenReply("已发货");
        List<String> events = new CopyOnWriteArrayList<>();

        AssistantStream stream = assistant(model).stream("s1", "查订单 9", new AssistantListener() {
            @Override
            public void onText(String delta) {
                events.add(delta);
            }

            @Override
            public void onToolCall(ToolCall call) {
                events.add("tool:" + call.name());
            }

            @Override
            public void onComplete(AssistantReply reply) {
                events.add("done");
            }

            @Override
            public void onError(RuntimeException error) {
                events.add("error");
            }
        });

        assertThat(stream.completion().join().text()).isEqualTo("已发货");
        assertThat(events).containsExactly("tool:order", "已", "发", "货", "done");
        assertThat(tools.calls).containsExactly("order:9:u1");
    }

    @Test
    void cancelledStreamShouldStopCallbacks() {
        StubChatModel model = new StubChatModel("m").thenHang();
        List<String> events = new ArrayList<>();
        AssistantStream stream = assistant(model).stream("s1", "hi", new AssistantListener() {
            @Override
            public void onText(String delta) {
                events.add(delta);
            }

            @Override
            public void onComplete(AssistantReply reply) {
                events.add("done");
            }

            @Override
            public void onError(RuntimeException error) {
                events.add("error");
            }
        });
        org.awaitility.Awaitility.await().until(() -> !model.requests.isEmpty());

        stream.cancel();

        assertThat(stream.completion()).isCancelled();
        org.awaitility.Awaitility.await().until(() -> model.cancelled);
        assertThat(events).isEmpty();
    }

    @Test
    void conversationIdShouldBeValidated() {
        ChatAssistant assistant = assistant(new StubChatModel("m"));
        assertThatThrownBy(() -> assistant.chat("../other", "hi")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> assistant.chat("a:b", "hi")).isInstanceOf(IllegalArgumentException.class);
    }

    private static String lastToolResult(StubChatModel model) {
        List<ChatMessage> messages = model.requests.getLast().messages();
        return messages.stream().filter(message -> message.role() == ChatMessage.Role.TOOL)
                .reduce((first, second) -> second).orElseThrow().content();
    }
}
