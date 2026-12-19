package com.chaos.web.reactive.ai;

import com.chaos.ai.ContentPart;
import com.chaos.ai.ToolCall;
import com.chaos.ai.assistant.AssistantListener;
import com.chaos.ai.assistant.AssistantReply;
import com.chaos.ai.assistant.AssistantStream;
import com.chaos.ai.assistant.ChatAssistant;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;
import com.chaos.core.exception.ChaosException;
import com.chaos.web.reactive.filter.ReactiveRequestContext;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 把 {@link ChatAssistant} 的流式对话输出为 WebFlux SSE 事件流，事件与 Servlet 版 {@code AssistantSse} 一致：
 * {@code text}、{@code reasoning}、{@code tool}、{@code done}、{@code error}。
 *
 * <pre>
 * &#64;PostMapping(path = "/api/assistant/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
 * public Flux&lt;ServerSentEvent&lt;Object&gt;&gt; chat(&#64;PathVariable String id, &#64;RequestBody MessageRequest request) {
 *     return AssistantFlux.stream(assistants.get("support"), id, request.message());
 * }
 * </pre>
 *
 * <p>当前用户与租户从 Reactor Context 中的请求上下文读取（由 {@code ReactiveTraceWebFilter} 与认证过滤器写入），
 * 订阅取消时取消模型调用。助手内部是阻塞调用，运行在它自己的虚拟线程上，不占用事件循环。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class AssistantFlux {

    private AssistantFlux() {
    }

    /**
     * 发送用户消息。
     */
    public static Flux<ServerSentEvent<Object>> stream(ChatAssistant assistant, String conversationId,
                                                       String message) {
        return events(listener -> assistant.stream(conversationId, message, listener));
    }

    /**
     * 发送多模态用户消息。
     *
     * @since 4.4.0
     */
    public static Flux<ServerSentEvent<Object>> stream(ChatAssistant assistant, String conversationId,
                                                       List<ContentPart> parts) {
        return events(listener -> assistant.stream(conversationId, parts, listener));
    }

    /**
     * 发送带可选前缀文本的多模态用户消息。
     *
     * @since 4.4.0
     */
    public static Flux<ServerSentEvent<Object>> stream(ChatAssistant assistant, String conversationId,
                                                       String message, List<ContentPart> parts) {
        return events(listener -> assistant.stream(conversationId, message, parts, listener));
    }

    /**
     * 确认等待中的工具调用。
     */
    public static Flux<ServerSentEvent<Object>> confirm(ChatAssistant assistant, String conversationId,
                                                        Collection<String> approvedToolCallIds) {
        return events(listener -> assistant.streamConfirm(conversationId, approvedToolCallIds, listener));
    }

    /**
     * 由任意启动方式生成事件流。
     */
    public static Flux<ServerSentEvent<Object>> events(Function<AssistantListener, AssistantStream> starter) {
        return ReactiveRequestContext.current().map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMapMany(context -> Flux.create(sink -> start(sink, context.orElse(null), starter)));
    }

    private static void start(FluxSink<ServerSentEvent<Object>> sink, RequestContextSnapshot context,
                              Function<AssistantListener, AssistantStream> starter) {
        AssistantListener listener = new AssistantListener() {
            @Override
            public void onText(String delta) {
                sink.next(event("text", delta));
            }

            @Override
            public void onReasoning(String delta) {
                sink.next(event("reasoning", delta));
            }

            @Override
            public void onToolCall(ToolCall call) {
                sink.next(event("tool", Map.of("name", call.name())));
            }

            @Override
            public void onComplete(AssistantReply reply) {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("text", reply.text());
                data.put("finishReason", reply.finishReason().name());
                data.put("usage", reply.usage());
                data.put("pendingToolCalls", reply.pendingToolCalls());
                sink.next(event("done", data));
                sink.complete();
            }

            @Override
            public void onError(RuntimeException error) {
                sink.next(event("error", error(error)));
                sink.complete();
            }
        };
        // 助手在调用线程上解析会话归属并捕获上下文，因此临时把 Reactor Context 中的请求上下文放到线程上
        RequestContextSnapshot previous = RequestContext.current().orElse(null);
        AssistantStream stream;
        try {
            if (context != null) {
                RequestContext.set(context);
            } else {
                RequestContext.clear();
            }
            stream = starter.apply(listener);
        } catch (RuntimeException e) {
            sink.next(event("error", error(e)));
            sink.complete();
            return;
        } finally {
            if (previous != null) {
                RequestContext.set(previous);
            } else {
                RequestContext.clear();
            }
        }
        sink.onCancel(stream::cancel);
    }

    private static ServerSentEvent<Object> event(String name, Object data) {
        return ServerSentEvent.builder(data).event(name).build();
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
}
