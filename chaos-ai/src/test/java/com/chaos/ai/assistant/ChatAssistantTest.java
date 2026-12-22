package com.chaos.ai.assistant;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ContentPart;
import com.chaos.ai.ModelCapabilities;
import com.chaos.ai.ToolCall;
import com.chaos.ai.memory.ChatMemory;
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
    void streamShouldForwardReasoningDeltas() {
        StubChatModel model = new StubChatModel("r1").thenReasoningReply("思考", "结论");
        List<String> events = new CopyOnWriteArrayList<>();

        AssistantStream stream = assistant(model).stream("s-r1", "分析一下", new AssistantListener() {
            @Override
            public void onText(String delta) {
                events.add("text:" + delta);
            }

            @Override
            public void onReasoning(String delta) {
                events.add("reasoning:" + delta);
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

        assertThat(stream.completion().join().text()).isEqualTo("结论");
        assertThat(events).containsExactly("reasoning:思", "reasoning:考", "text:结", "text:论", "done");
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
    void multimodalTurnShouldSendMediaToModelAndPersistPlaceholder() {
        StubChatModel model = new StubChatModel("vl", new ModelCapabilities(true, true, true, 0))
                .thenToolCalls("", new ToolCall("c1", "order", "{\"orderNo\":\"1001\"}"))
                .thenReply("订单已发货")
                .thenReply("好的")
                .thenReply("流式收到")
                .thenReply("纯文本回复")
                .thenReply("带文本流式");
        ChatAssistant assistant = assistant(model);
        ContentPart.ImageDataPart image = ContentPart.imageData("image/png", "AQID");
        ContentPart.ImageUrlPart url = ContentPart.imageUrl("https://cdn.example.com/receipt.png");

        AssistantReply reply = assistant.chat("s1", "查一下这张截图里的订单", List.of(image));
        assertThat(reply.text()).isEqualTo("订单已发货");
        // 本轮工具调用循环内模型始终能看到原始图片
        assertThat(model.requests.get(0).messages().getFirst().hasMedia()).isTrue();
        assertThat(model.requests.get(0).messages().getFirst().parts())
                .containsExactly(ContentPart.text("查一下这张截图里的订单"), image);
        assertThat(model.requests.get(1).messages().getFirst().hasMedia()).isTrue();

        // 写入历史与下一轮请求中图片已被替换为占位文本
        ChatMessage stored = assistant.history("s1").getFirst();
        assertThat(stored).isEqualTo(ChatMessage.user("查一下这张截图里的订单\n[图片]"));
        assertThat(stored.hasMedia()).isFalse();

        assistant.chat("s1", "谢谢");
        assertThat(model.requests.get(2).messages().getFirst()).isEqualTo(ChatMessage.user("查一下这张截图里的订单\n[图片]"));

        // 流式发送与纯图片消息
        List<String> events = new CopyOnWriteArrayList<>();
        AssistantStream stream = assistant.stream("s2", List.of(url), new AssistantListener() {
            @Override
            public void onText(String delta) {
                events.add(delta);
            }

            @Override
            public void onComplete(AssistantReply r) {
                events.add("done");
            }

            @Override
            public void onError(RuntimeException error) {
                events.add("error");
            }
        });
        assertThat(stream.completion().join().text()).isEqualTo("流式收到");
        assertThat(model.requests.get(3).messages().getFirst().parts()).containsExactly(url);
        assertThat(assistant.history("s2").getFirst()).isEqualTo(ChatMessage.user("[图片]"));
        assertThat(events).containsExactly("流", "式", "收", "到", "done");

        // 同步与流式其余重载、非法媒体快速失败
        assertThat(assistant.chat("s3", List.of(ContentPart.text("仅文本"))).text()).isEqualTo("纯文本回复");
        assertThat(model.requests.get(4).messages().getFirst().hasMedia()).isFalse();
        AssistantStream withText = assistant.stream("s4", "说明", List.of(image), new AssistantListener() {
            @Override
            public void onText(String delta) {
            }

            @Override
            public void onComplete(AssistantReply r) {
            }

            @Override
            public void onError(RuntimeException error) {
            }
        });
        assertThat(withText.completion().join().text()).isEqualTo("带文本流式");
        assertThat(assistant.history("s4").getFirst()).isEqualTo(ChatMessage.user("说明\n[图片]"));
        assertThatThrownBy(() -> assistant.stream("s5", List.of(), new AssistantListener() {
            @Override
            public void onText(String delta) {
            }

            @Override
            public void onComplete(AssistantReply r) {
            }

            @Override
            public void onError(RuntimeException error) {
            }
        })).isInstanceOf(IllegalArgumentException.class);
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

    /**
     * 第一个确认还在执行工具时，第二个确认必须被拒绝；直接追问则告诉模型结果未知。
     */
    @Test
    void concurrentConfirmShouldRunToolOnlyOnce() {
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "slow", "{}"))
                .thenReply("追问的回复").thenReply("已执行");
        ChatAssistant[] self = new ChatAssistant[1];
        List<String> runs = new ArrayList<>();
        self[0] = ChatAssistant.builder(model).tools(AnnotatedTools.from(new Object() {
            @AiTool(description = "敏感操作", confirm = true)
            public String slow() {
                runs.add("run");
                assertThatThrownBy(() -> self[0].confirm("s1", Set.of("c1")))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("already being executed");
                self[0].chat("s1", "好了吗");
                return "ok";
            }
        })).build();
        self[0].chat("s1", "执行");

        assertThat(self[0].confirm("s1", Set.of("c1")).text()).isEqualTo("已执行");

        assertThat(runs).hasSize(1);
        List<ChatMessage> followUp = model.requests.get(1).messages();
        assertThat(followUp.get(followUp.size() - 2).content()).isEqualTo(ChatAssistant.OUTCOME_UNKNOWN);
    }

    /**
     * 读到旧历史的确认请求在认领成功后必须重新读取历史，不能再次执行已经完成的调用。
     */
    @Test
    void confirmWithStaleHistoryShouldNotRunToolAgain() {
        InMemoryChatMemory store = new InMemoryChatMemory();
        ChatAssistant[] self = new ChatAssistant[1];
        boolean[] race = new boolean[1];
        ChatMemory memory = new ChatMemory() {
            @Override
            public List<ChatMessage> load(String key) {
                List<ChatMessage> loaded = store.load(key);
                if (race[0]) {
                    race[0] = false;
                    self[0].confirm("s1", Set.of("c1"));
                }
                return loaded;
            }

            @Override
            public void append(String key, List<ChatMessage> messages) {
                store.append(key, messages);
            }

            @Override
            public void clear(String key) {
                store.clear(key);
            }

            @Override
            public boolean claimToolCall(String key, String toolCallId) {
                return store.claimToolCall(key, toolCallId);
            }

            @Override
            public void releaseToolCall(String key, String toolCallId) {
                store.releaseToolCall(key, toolCallId);
            }
        };
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "cancel", "{\"orderNo\":\"1\"}")).thenReply("已取消");
        self[0] = ChatAssistant.builder(model).memory(memory).tools(AnnotatedTools.from(tools)).build();
        self[0].chat("s1", "取消 1");

        race[0] = true;
        assertThatThrownBy(() -> self[0].confirm("s1", Set.of("c1"))).isInstanceOf(IllegalStateException.class);

        assertThat(tools.calls).containsExactly("cancel:1");
    }

    /**
     * 工具已执行但历史写入失败时保留认领，重试不能再次执行。
     */
    @Test
    void retryAfterHistoryWriteFailureShouldNotRunToolAgain() {
        InMemoryChatMemory store = new InMemoryChatMemory();
        boolean[] down = new boolean[1];
        ChatMemory memory = new ChatMemory() {
            @Override
            public List<ChatMessage> load(String key) {
                return store.load(key);
            }

            @Override
            public void append(String key, List<ChatMessage> messages) {
                if (down[0]) {
                    throw new IllegalStateException("redis down");
                }
                store.append(key, messages);
            }

            @Override
            public void clear(String key) {
                store.clear(key);
            }

            @Override
            public boolean claimToolCall(String key, String toolCallId) {
                return store.claimToolCall(key, toolCallId);
            }

            @Override
            public void releaseToolCall(String key, String toolCallId) {
                store.releaseToolCall(key, toolCallId);
            }
        };
        StubChatModel model = new StubChatModel("m")
                .thenToolCalls("", new ToolCall("c1", "cancel", "{\"orderNo\":\"1\"}")).thenReply("已取消");
        ChatAssistant assistant = ChatAssistant.builder(model).memory(memory)
                .tools(AnnotatedTools.from(tools)).build();
        assistant.chat("s1", "取消 1");
        down[0] = true;
        assertThatThrownBy(() -> assistant.confirm("s1", Set.of("c1"))).hasMessage("redis down");
        down[0] = false;

        assertThatThrownBy(() -> assistant.confirm("s1", Set.of("c1")))
                .hasMessageContaining("already being executed");

        assertThat(tools.calls).containsExactly("cancel:1");
    }
}
