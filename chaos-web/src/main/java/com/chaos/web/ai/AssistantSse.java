package com.chaos.web.ai;

import com.chaos.ai.ContentPart;
import com.chaos.ai.ToolCall;
import com.chaos.ai.assistant.AssistantListener;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.AssistantStream;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.core.exception.ChaosException;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 把 {@link ChatAssistant} 的流式对话输出为 Server-Sent Events。事件：
 *
 * <ul>
 *     <li>{@code text}：一段回复文本，data 为纯文本；</li>
 *     <li>{@code reasoning}：一段推理过程文本，data 为纯文本（仅推理模型触发）；</li>
 *     <li>{@code tool}：即将执行的工具，data 为 {@code {"name": ...}}（不含参数）；</li>
 *     <li>{@code done}：本轮结束，data 为 {@code {"text", "finishReason", "usage", "pendingToolCalls"}}，
 *     {@code pendingToolCalls} 非空时等待用户确认；</li>
 *     <li>{@code error}：失败，data 为 {@code {"code", "message"}}，message 可直接展示给用户。</li>
 * </ul>
 *
 * <pre>
 * &#64;PostMapping(path = "/api/assistant/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
 * public SseEmitter chat(&#64;PathVariable String id, &#64;RequestBody MessageRequest request) {
 *     return AssistantSse.stream(assistants.get("support"), id, request.message());
 * }
 * </pre>
 *
 * <p>客户端断开或超时时取消模型调用。必须在请求线程上调用，以便带上当前用户与租户。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class AssistantSse {

    /** 默认超时。 */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(5);

    private AssistantSse() {
    }

    /**
     * 发送用户消息并以 SSE 返回。
     */
    public static SseEmitter stream(ChatAssistant assistant, String conversationId, String message) {
        return emit(DEFAULT_TIMEOUT, listener -> assistant.stream(conversationId, message, listener));
    }

    /**
     * 发送多模态用户消息并以 SSE 返回。
     *
     * @since 4.4.0
     */
    public static SseEmitter stream(ChatAssistant assistant, String conversationId, List<ContentPart> parts) {
        return emit(DEFAULT_TIMEOUT, listener -> assistant.stream(conversationId, parts, listener));
    }

    /**
     * 发送带可选前缀文本的多模态用户消息并以 SSE 返回。
     *
     * @since 4.4.0
     */
    public static SseEmitter stream(ChatAssistant assistant, String conversationId, String message,
                                    List<ContentPart> parts) {
        return emit(DEFAULT_TIMEOUT, listener -> assistant.stream(conversationId, message, parts, listener));
    }

    /**
     * 确认等待中的工具调用并以 SSE 返回。
     */
    public static SseEmitter confirm(ChatAssistant assistant, String conversationId,
                                     Collection<String> approvedToolCallIds) {
        return emit(DEFAULT_TIMEOUT, listener -> assistant.streamConfirm(conversationId, approvedToolCallIds, listener));
    }

    /**
     * 自定义超时。
     */
    public static SseEmitter emit(Duration timeout, Function<AssistantListener, AssistantStream> starter) {
        SseEmitter emitter = new SseEmitter(timeout.toMillis());
        AssistantStream stream = starter.apply(new AssistantListener() {
            @Override
            public void onText(String delta) {
                send(emitter, SseEmitter.event().name("text").data(delta, MediaType.TEXT_PLAIN));
            }

            @Override
            public void onReasoning(String delta) {
                send(emitter, SseEmitter.event().name("reasoning").data(delta, MediaType.TEXT_PLAIN));
            }

            @Override
            public void onToolCall(ToolCall call) {
                send(emitter, SseEmitter.event().name("tool").data(Map.of("name", call.name()),
                        MediaType.APPLICATION_JSON));
            }

            @Override
            public void onComplete(AssistantReply reply) {
                if (send(emitter, SseEmitter.event().name("done").data(done(reply), MediaType.APPLICATION_JSON))) {
                    emitter.complete();
                }
            }

            @Override
            public void onError(RuntimeException error) {
                if (send(emitter, SseEmitter.event().name("error").data(error(error), MediaType.APPLICATION_JSON))) {
                    emitter.complete();
                }
            }
        });
        emitter.onCompletion(stream::cancel);
        emitter.onTimeout(stream::cancel);
        emitter.onError(failure -> stream.cancel());
        return emitter;
    }

    static Map<String, Object> done(AssistantReply reply) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("text", reply.text());
        data.put("finishReason", reply.finishReason().name());
        data.put("usage", reply.usage());
        data.put("pendingToolCalls", reply.pendingToolCalls());
        return data;
    }

    static Map<String, Object> error(RuntimeException error) {
        if (error instanceof ChaosException chaos) {
            return Map.of("code", chaos.errorCode().code(), "message", chaos.getMessage());
        }
        if (error instanceof IllegalStateException || error instanceof IllegalArgumentException) {
            return Map.of("code", "AI_ASSISTANT_BAD_REQUEST", "message", error.getMessage());
        }
        return Map.of("code", "AI_ASSISTANT_ERROR", "message", "assistant failed");
    }

    private static boolean send(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
            return true;
        } catch (IOException | IllegalStateException e) {
            // 客户端已断开，onError / onCompletion 会取消对话
            return false;
        }
    }
}
