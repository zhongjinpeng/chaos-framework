package com.chaos.ai.assistant;

import com.chaos.ai.AiErrorCode;
import com.chaos.ai.AiException;
import com.chaos.ai.ChatMessage;
import com.chaos.ai.ChatModel;
import com.chaos.ai.ChatRequest;
import com.chaos.ai.ChatResponse;
import com.chaos.ai.ChatStreamHandle;
import com.chaos.ai.ChatStreamListener;
import com.chaos.ai.ContentPart;
import com.chaos.ai.FinishReason;
import com.chaos.ai.TokenUsage;
import com.chaos.ai.ToolCall;
import com.chaos.ai.ToolSpec;
import com.chaos.ai.memory.ChatMemory;
import com.chaos.ai.memory.ConversationWindow;
import com.chaos.ai.memory.InMemoryChatMemory;
import com.chaos.ai.prompt.PromptTemplate;
import com.chaos.ai.support.ToolCallListener;
import com.chaos.ai.support.ToolInvoker;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.core.context.ContextPropagation;
import com.chaos.core.context.RequestContext;
import com.chaos.core.context.RequestContextSnapshot;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 带记忆与工具的对话助手：加载历史 → 调用模型 → 执行工具 → 再调用模型，直到模型给出最终回复。
 *
 * <ul>
 *     <li>历史按“租户 + 用户 + 助手 + 会话 ID”隔离，用户只能访问自己的会话；没有登录上下文时归入匿名空间。</li>
 *     <li>需要确认的工具（{@code @AiTool(confirm = true)}）不会自动执行：本轮暂停并返回
 *     {@link AssistantReply#pendingToolCalls()}，用户确认后调用 {@link #confirm} 继续。用户没有确认而是直接追问时，
 *     待确认的调用视为取消。</li>
 *     <li>工具出错时把错误信息返回给模型，由模型决定如何回复；参数错误（{@code ToolArgumentException}）
 *     与业务异常（{@code BizException}）的消息会告诉模型，其它异常只返回通用错误并记录日志。</li>
 *     <li>等待确认的工具调用执行前先通过 {@link ChatMemory#claimToolCall} 原子认领，并发确认只有一个请求会执行，
 *     其余抛出 {@link IllegalStateException}。除此之外同一会话的并发请求不加锁，界面上应在一轮结束前禁止再次发送。</li>
 * </ul>
 *
 * @author Michael
 * @since 4.1.0
 */
public final class ChatAssistant {

    /** 用户拒绝执行时返回给模型的结果。 */
    public static final String DECLINED = "{\"error\":\"the user declined to run this tool\"}";
    /** 用户没有确认就继续对话时返回给模型的结果。 */
    public static final String NOT_CONFIRMED = "{\"error\":\"the user did not confirm this tool call, it was not run\"}";
    /** 调用已被另一个请求认领、结果未知时返回给模型的结果。 */
    static final String OUTCOME_UNKNOWN =
            "{\"error\":\"this tool call may already have run, its outcome is unknown; check before trying again\"}";
    /** 工具调用轮数达到上限时追加的说明。 */
    public static final String ROUND_LIMIT_NOTICE = "（本轮工具调用次数已达上限，请换个方式提问或缩小范围。）";

    private static final System.Logger LOGGER = System.getLogger(ChatAssistant.class.getName());
    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final String name;
    private final ChatModel model;
    private final Function<String, PromptTemplate> prompt;
    private final String system;
    private final ChatMemory memory;
    private final List<Supplier<? extends Collection<? extends ToolCallback>>> toolSources;
    private volatile Map<String, ToolCallback> tools;
    private volatile List<ToolSpec> toolSpecs;
    private final int maxToolRounds;
    private final int maxHistoryMessages;
    private final ToolInvoker toolInvoker;
    private final Integer maxTokens;
    private final String keyPrefix;
    private final Executor executor;

    private ChatAssistant(Builder builder) {
        this.name = builder.name;
        this.model = Objects.requireNonNull(builder.model, "model");
        this.system = builder.system;
        this.prompt = builder.prompt;
        this.memory = builder.memory != null ? builder.memory : new InMemoryChatMemory();
        this.toolSources = List.copyOf(builder.toolSources);
        this.maxToolRounds = positive(builder.maxToolRounds, "maxToolRounds");
        this.maxHistoryMessages = positive(builder.maxHistoryMessages, "maxHistoryMessages");
        int maxToolResultChars = positive(builder.maxToolResultChars, "maxToolResultChars");
        this.toolInvoker = new ToolInvoker(builder.toolCallListeners, maxToolResultChars, Clock.systemUTC());
        this.maxTokens = builder.maxTokens;
        this.keyPrefix = builder.keyPrefix;
        this.executor = builder.executor != null ? builder.executor
                : task -> Thread.ofVirtual().name("chaos-ai-assistant-" + name).start(task);
    }

    public static Builder builder(ChatModel model) {
        return new Builder(model);
    }

    public String name() {
        return name;
    }

    /**
     * 助手可用的工具定义。首次调用时解析延迟提供的工具。
     *
     * @throws IllegalArgumentException 工具名称重复，或延迟来源解析失败
     */
    public List<ToolSpec> toolSpecs() {
        resolveTools();
        return toolSpecs;
    }

    private Map<String, ToolCallback> tools() {
        resolveTools();
        return tools;
    }

    private void resolveTools() {
        if (tools != null) {
            return;
        }
        synchronized (this) {
            if (tools != null) {
                return;
            }
            Map<String, ToolCallback> byName = new LinkedHashMap<>();
            for (Supplier<? extends Collection<? extends ToolCallback>> source : toolSources) {
                for (ToolCallback tool : source.get()) {
                    if (byName.putIfAbsent(tool.spec().name(), tool) != null) {
                        throw new IllegalArgumentException("duplicate AI tool name '" + tool.spec().name() + "'");
                    }
                }
            }
            toolSpecs = byName.values().stream().map(ToolCallback::spec).toList();
            tools = Collections.unmodifiableMap(byName);
        }
    }

    /**
     * 发送一条用户消息，同步返回本轮结果。
     */
    public AssistantReply chat(String conversationId, String message) {
        requireText(message);
        return run(key(conversationId), ChatMessage.user(message), null, this::callSync, NoopListener.INSTANCE, null);
    }

    /**
     * 发送一条多模态用户消息，同步返回本轮结果。写入对话历史时会自动把媒体片段替换为占位文本。
     */
    public AssistantReply chat(String conversationId, List<ContentPart> parts) {
        return run(key(conversationId), ChatMessage.user(parts), null, this::callSync, NoopListener.INSTANCE, null);
    }

    /**
     * 发送一条带可选前缀文本的多模态用户消息，同步返回本轮结果。写入对话历史时会自动把媒体片段替换为占位文本。
     */
    public AssistantReply chat(String conversationId, String message, List<ContentPart> parts) {
        return run(key(conversationId), ChatMessage.user(message, parts), null, this::callSync,
                NoopListener.INSTANCE, null);
    }

    /**
     * 确认等待中的工具调用并继续：{@code approvedToolCallIds} 中的执行，其余视为用户拒绝。
     *
     * @throws IllegalStateException 没有等待确认的工具调用，或该调用正由另一个请求执行
     */
    public AssistantReply confirm(String conversationId, Collection<String> approvedToolCallIds) {
        return run(key(conversationId), null, Set.copyOf(approvedToolCallIds), this::callSync,
                NoopListener.INSTANCE, null);
    }

    /**
     * 流式发送一条用户消息。在工作线程上执行，发起时的请求上下文（租户、用户、链路等）会带过去。
     */
    public AssistantStream stream(String conversationId, String message, AssistantListener listener) {
        requireText(message);
        return start(key(conversationId), ChatMessage.user(message), null, listener);
    }

    /**
     * 流式发送一条多模态用户消息。在工作线程上执行，发起时的请求上下文（租户、用户、链路等）会带过去。
     * 写入对话历史时会自动把媒体片段替换为占位文本。
     */
    public AssistantStream stream(String conversationId, List<ContentPart> parts, AssistantListener listener) {
        return start(key(conversationId), ChatMessage.user(parts), null, listener);
    }

    /**
     * 流式发送一条带可选前缀文本的多模态用户消息。写入对话历史时会自动把媒体片段替换为占位文本。
     */
    public AssistantStream stream(String conversationId, String message, List<ContentPart> parts,
                                  AssistantListener listener) {
        return start(key(conversationId), ChatMessage.user(message, parts), null, listener);
    }

    /**
     * 流式确认等待中的工具调用并继续。
     */
    public AssistantStream streamConfirm(String conversationId, Collection<String> approvedToolCallIds,
                                         AssistantListener listener) {
        return start(key(conversationId), null, Set.copyOf(approvedToolCallIds), listener);
    }

    /**
     * 当前用户在该会话中的历史。
     */
    public List<ChatMessage> history(String conversationId) {
        return memory.load(key(conversationId));
    }

    /**
     * 当前等待确认的工具调用。
     */
    public List<PendingToolCall> pending(String conversationId) {
        return unanswered(memory.load(key(conversationId))).stream().map(this::pendingOf).toList();
    }

    /**
     * 删除当前用户的该会话。
     */
    public void clear(String conversationId) {
        memory.clear(key(conversationId));
    }

    private String key(String conversationId) {
        if (conversationId == null || !CONVERSATION_ID.matcher(conversationId).matches()) {
            throw new IllegalArgumentException("conversationId must match [A-Za-z0-9_-]{1,64}");
        }
        RequestContextSnapshot context = RequestContext.current().orElse(null);
        String tenant = context == null || context.tenantId().isBlank() ? "-" : context.tenantId();
        String user = context == null || context.userId().isBlank() ? "-" : context.userId();
        return keyPrefix + tenant + ":" + user + ":" + name + ":" + conversationId;
    }

    private AssistantStream start(String key, ChatMessage userMessage, Set<String> approved,
                                  AssistantListener listener) {
        Objects.requireNonNull(listener, "listener");
        StreamRun run = new StreamRun(listener);
        executor.execute(ContextPropagation.wrap(() -> {
            try {
                run.complete(run(key, userMessage, approved, run::call, run.listener, run));
            } catch (Cancelled ignored) {
                // 调用方已取消，不再回调
            } catch (RuntimeException e) {
                run.fail(e);
            }
        }));
        return run;
    }

    private AssistantReply run(String key, ChatMessage userMessage, Set<String> approved, RoundCaller caller,
                               AssistantListener listener, StreamRun stream) {
        List<ChatMessage> history = ConversationWindow.recent(memory.load(key), maxHistoryMessages);
        List<ToolCall> waiting = unanswered(history);
        List<ChatMessage> added = new ArrayList<>();
        List<String> claimed = new ArrayList<>();
        Set<String> claimedElsewhere = new HashSet<>();
        boolean executedTools = false;
        // 已确认的工具执行后、结果写入历史前为 false：此时不能释放认领，否则重试会重复执行
        boolean releasable = true;
        try {
            for (ToolCall call : waiting) {
                if (userMessage == null && !approved.contains(call.id())) {
                    continue;
                }
                if (memory.claimToolCall(key, call.id())) {
                    claimed.add(call.id());
                } else if (userMessage == null) {
                    throw new IllegalStateException("tool call " + call.id() + " is already being executed");
                } else {
                    claimedElsewhere.add(call.id());
                }
            }
            if (!claimed.isEmpty()) {
                // 认领之前另一个请求可能刚执行完并释放认领，必须以认领之后的历史为准
                history = ConversationWindow.recent(memory.load(key), maxHistoryMessages);
                waiting = unanswered(history);
            }
            if (userMessage != null) {
                for (ToolCall call : waiting) {
                    added.add(ChatMessage.toolResult(call.id(),
                            claimedElsewhere.contains(call.id()) ? OUTCOME_UNKNOWN : NOT_CONFIRMED));
                }
                added.add(userMessage);
            } else {
                if (waiting.isEmpty()) {
                    throw new IllegalStateException("no tool call is waiting for confirmation");
                }
                for (ToolCall call : waiting) {
                    if (claimed.contains(call.id())) {
                        releasable = false;
                        added.add(execute(call, listener));
                        executedTools = true;
                    } else {
                        added.add(ChatMessage.toolResult(call.id(), DECLINED));
                    }
                }
            }
            PromptTemplate template = prompt == null ? null : prompt.apply(key);
            String systemPrompt = template == null ? system : template.content();
            String promptRef = template == null ? null : template.ref();
            TokenUsage usage = TokenUsage.EMPTY;
            ChatResponse last = null;
            List<PendingToolCall> pending = List.of();
            for (int round = 1; ; round++) {
                if (stream != null) {
                    stream.checkCancelled();
                }
                List<ChatMessage> messages = new ArrayList<>(history);
                messages.addAll(added);
                last = caller.call(new ChatRequest(systemPrompt, messages, toolSpecs(), maxTokens, Map.of(),
                        null, promptRef));
                usage = usage.plus(last.usage());
                if (!last.text().isEmpty() || last.hasToolCalls()) {
                    added.add(last.toMessage());
                }
                if (!last.hasToolCalls()) {
                    break;
                }
                List<PendingToolCall> needConfirmation = new ArrayList<>();
                for (ToolCall call : last.toolCalls()) {
                    ToolCallback tool = tools().get(call.name());
                    if (tool == null) {
                        added.add(ChatMessage.toolResult(call.id(), error("unknown tool '" + call.name() + "'")));
                    } else if (tool.requiresConfirmation()) {
                        // 参数有误时直接让模型修正，不拿一个必然失败的操作去问用户
                        Optional<ToolInvoker.Result> refused =
                                toolInvoker.check("assistant", tool, call.argumentsJson());
                        if (refused.isPresent()) {
                            added.add(ChatMessage.toolResult(call.id(), error(refused.get().text())));
                        } else {
                            needConfirmation.add(pendingOf(call));
                        }
                    } else {
                        added.add(execute(call, listener));
                        executedTools = true;
                    }
                }
                if (!needConfirmation.isEmpty()) {
                    pending = needConfirmation;
                    break;
                }
                if (round >= maxToolRounds) {
                    added.add(ChatMessage.assistant(ROUND_LIMIT_NOTICE));
                    listener.onText(ROUND_LIMIT_NOTICE);
                    memory.append(key, withoutMedia(added));
                    releasable = true;
                    return new AssistantReply(ROUND_LIMIT_NOTICE, FinishReason.OTHER, usage, List.of());
                }
            }
            memory.append(key, withoutMedia(added));
            releasable = true;
            return new AssistantReply(last.text(), last.finishReason(), usage, pending);
        } catch (RuntimeException e) {
            // 已经执行过的工具有副作用，必须记入历史，避免模型重试时重复执行；没有副作用时丢弃本轮
            if (executedTools) {
                try {
                    memory.append(key, withoutMedia(added));
                    releasable = true;
                } catch (RuntimeException saveFailure) {
                    e.addSuppressed(saveFailure);
                }
            }
            throw e;
        } finally {
            if (releasable) {
                releaseClaims(key, claimed);
            }
        }
    }

    private void releaseClaims(String key, List<String> toolCallIds) {
        for (String id : toolCallIds) {
            try {
                memory.releaseToolCall(key, id);
            } catch (RuntimeException e) {
                LOGGER.log(System.Logger.Level.WARNING, "failed to release AI tool call claim, it will expire", e);
            }
        }
    }

    private static List<ChatMessage> withoutMedia(List<ChatMessage> messages) {
        return messages.stream().map(ChatMessage::withoutMedia).toList();
    }

    private ChatMessage execute(ToolCall call, AssistantListener listener) {
        ToolCallback tool = tools().get(call.name());
        if (tool == null) {
            return ChatMessage.toolResult(call.id(), error("unknown tool '" + call.name() + "'"));
        }
        listener.onToolCall(call);
        ToolInvoker.Result result = toolInvoker.invoke("assistant", tool, call.argumentsJson());
        return ChatMessage.toolResult(call.id(), result.error() ? error(result.text()) : result.text());
    }

    private PendingToolCall pendingOf(ToolCall call) {
        ToolCallback tool = tools().get(call.name());
        return new PendingToolCall(call.id(), call.name(), call.argumentsJson(),
                tool == null ? "" : tool.spec().description());
    }

    /**
     * 最后一条助手消息中还没有结果的工具调用；之后已经有用户消息时为空。
     */
    static List<ToolCall> unanswered(List<ChatMessage> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatMessage message = history.get(i);
            if (message.role() == ChatMessage.Role.USER) {
                return List.of();
            }
            if (message.role() == ChatMessage.Role.ASSISTANT) {
                Set<String> answered = new HashSet<>();
                for (ChatMessage later : history.subList(i + 1, history.size())) {
                    answered.add(later.toolCallId());
                }
                return message.toolCalls().stream().filter(call -> !answered.contains(call.id())).toList();
            }
        }
        return List.of();
    }

    private ChatResponse callSync(ChatRequest request) {
        return model.chat(request);
    }

    private static String error(String message) {
        StringBuilder escaped = new StringBuilder("{\"error\":\"");
        for (char c : String.valueOf(message).toCharArray()) {
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.append("\"}").toString();
    }

    private static void requireText(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }

    private static int positive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    @FunctionalInterface
    private interface RoundCaller {
        ChatResponse call(ChatRequest request);
    }

    private static final class Cancelled extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Cancelled() {
            super("cancelled", null, false, false);
        }
    }

    private enum NoopListener implements AssistantListener {
        INSTANCE;

        @Override
        public void onText(String delta) {
        }

        @Override
        public void onComplete(AssistantReply reply) {
        }

        @Override
        public void onError(RuntimeException error) {
        }
    }

    /**
     * 一次流式对话：在工作线程上逐轮调用模型的流式接口并等待其结束。
     */
    private final class StreamRun implements AssistantStream {

        private final AssistantListener listener;
        private final CompletableFuture<AssistantReply> completion = new CompletableFuture<>();
        private volatile boolean cancelled;
        private volatile ChatStreamHandle current;

        StreamRun(AssistantListener delegate) {
            this.listener = new AssistantListener() {
                @Override
                public void onText(String delta) {
                    if (!cancelled) {
                        delegate.onText(delta);
                    }
                }

                @Override
                public void onReasoning(String delta) {
                    if (!cancelled) {
                        delegate.onReasoning(delta);
                    }
                }

                @Override
                public void onToolCall(ToolCall call) {
                    if (!cancelled) {
                        delegate.onToolCall(call);
                    }
                }

                @Override
                public void onComplete(AssistantReply reply) {
                    delegate.onComplete(reply);
                }

                @Override
                public void onError(RuntimeException error) {
                    delegate.onError(error);
                }
            };
            completion.whenComplete((reply, error) -> {
                if (completion.isCancelled()) {
                    cancel();
                }
            });
        }

        ChatResponse call(ChatRequest request) {
            ChatStreamHandle handle = model.stream(request, new ChatStreamListener() {
                @Override
                public void onText(String delta) {
                    listener.onText(delta);
                }

                @Override
                public void onReasoning(String delta) {
                    listener.onReasoning(delta);
                }

                @Override
                public void onComplete(ChatResponse response) {
                }

                @Override
                public void onError(AiException error) {
                }
            });
            current = handle;
            if (cancelled) {
                handle.cancel();
            }
            try {
                return handle.completion().join();
            } catch (CancellationException e) {
                throw new Cancelled();
            } catch (CompletionException e) {
                if (cancelled) {
                    throw new Cancelled();
                }
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new AiException(AiErrorCode.AI_PROVIDER_ERROR, model.info().provider(), 0,
                        String.valueOf(cause), cause);
            }
        }

        void checkCancelled() {
            if (cancelled) {
                throw new Cancelled();
            }
        }

        void complete(AssistantReply reply) {
            if (cancelled) {
                return;
            }
            try {
                listener.onComplete(reply);
            } finally {
                completion.complete(reply);
            }
        }

        void fail(RuntimeException error) {
            if (cancelled) {
                return;
            }
            try {
                listener.onError(error);
            } finally {
                completion.completeExceptionally(error);
            }
        }

        @Override
        public void cancel() {
            if (cancelled) {
                return;
            }
            cancelled = true;
            ChatStreamHandle handle = current;
            if (handle != null) {
                handle.cancel();
            }
            completion.cancel(false);
        }

        @Override
        public CompletableFuture<AssistantReply> completion() {
            return completion;
        }
    }

    /**
     * 助手构建器。
     */
    public static final class Builder {

        private final ChatModel model;
        private String name = "assistant";
        private String system;
        private Function<String, PromptTemplate> prompt;
        private ChatMemory memory;
        private final List<Supplier<? extends Collection<? extends ToolCallback>>> toolSources = new ArrayList<>();
        private int maxToolRounds = 8;
        private int maxHistoryMessages = 40;
        private int maxToolResultChars = 20_000;
        private List<ToolCallListener> toolCallListeners = List.of();
        private Integer maxTokens;
        private String keyPrefix = "chaos:ai:chat:";
        private Executor executor;

        private Builder(ChatModel model) {
            this.model = model;
        }

        /**
         * 助手名称，参与会话隔离；不同助手的同名会话互不可见。
         */
        public Builder name(String name) {
            if (name == null || !CONVERSATION_ID.matcher(name).matches()) {
                throw new IllegalArgumentException("name must match [A-Za-z0-9_-]{1,64}");
            }
            this.name = name;
            return this;
        }

        /**
         * 系统提示词。
         */
        public Builder system(String system) {
            this.system = system;
            return this;
        }

        /**
         * 按会话选择系统提示词的版本，优先于 {@link #system(String)}。每轮对话开始时调用一次，参数是会话的存储 key，
         * 可直接用作 {@code Prompts.get(name, rolloutKey)} 的分流键，使同一会话始终使用同一版本。
         * 返回的内容原样作为系统提示词，变量需事先填充。
         *
         * @since 4.4.0
         */
        public Builder prompt(Function<String, PromptTemplate> prompt) {
            this.prompt = prompt;
            return this;
        }

        /**
         * 对话历史存储，默认进程内存储（只适合开发）。
         */
        public Builder memory(ChatMemory memory) {
            this.memory = memory;
            return this;
        }

        /**
         * 可用的工具。
         */
        public Builder tools(Collection<? extends ToolCallback> tools) {
            List<ToolCallback> copy = List.copyOf(tools);
            this.toolSources.add(() -> copy);
            return this;
        }

        /**
         * 延迟提供的工具，首次对话（或 {@link ChatAssistant#toolSpecs()}）时才解析。Spring 环境下工具 Bean
         * 可能依赖助手本身，用它避免循环依赖。
         */
        public Builder tools(Supplier<? extends Collection<? extends ToolCallback>> tools) {
            this.toolSources.add(Objects.requireNonNull(tools, "tools"));
            return this;
        }

        /**
         * 每轮对话最多连续调用工具的次数，默认 8。
         */
        public Builder maxToolRounds(int maxToolRounds) {
            this.maxToolRounds = maxToolRounds;
            return this;
        }

        /**
         * 每次请求最多带上的历史消息数，默认 40。
         */
        public Builder maxHistoryMessages(int maxHistoryMessages) {
            this.maxHistoryMessages = maxHistoryMessages;
            return this;
        }

        /**
         * 单个工具结果的最大字符数，超出截断，默认 20000。
         */
        public Builder maxToolResultChars(int maxToolResultChars) {
            this.maxToolResultChars = maxToolResultChars;
            return this;
        }

        /**
         * 每次执行工具后的通知，用于审计与指标，渠道为 {@code assistant}。
         *
         * @since 4.4.0
         */
        public Builder toolCallListeners(Collection<? extends ToolCallListener> listeners) {
            this.toolCallListeners = List.copyOf(listeners);
            return this;
        }

        /**
         * 每次模型调用的最大输出 token 数，默认使用模型配置。
         */
        public Builder maxTokens(Integer maxTokens) {
            this.maxTokens = maxTokens;
            return this;
        }

        /**
         * 会话存储 key 前缀，默认 {@code chaos:ai:chat:}。
         */
        public Builder keyPrefix(String keyPrefix) {
            this.keyPrefix = Objects.requireNonNull(keyPrefix, "keyPrefix");
            return this;
        }

        /**
         * 流式对话的执行器，默认每次一个虚拟线程。任务提交前已经包装了请求上下文传播；
         * 需要传播 Spring Security 上下文时由调用方包装（自动装配已处理）。
         */
        public Builder executor(Executor executor) {
            this.executor = executor;
            return this;
        }

        public ChatAssistant build() {
            return new ChatAssistant(this);
        }
    }
}
