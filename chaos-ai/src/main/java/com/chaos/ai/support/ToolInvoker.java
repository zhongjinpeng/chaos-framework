package com.chaos.ai.support;

import com.chaos.ai.tool.ToolArgumentException;
import com.chaos.ai.tool.ToolCallback;
import com.chaos.core.exception.BizException;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 在当前用户上下文中执行工具并通知监听器。业务异常与参数错误的信息返回给模型，其它异常只写日志。
 *
 * @author Michael
 * @since 4.4.0
 */
public final class ToolInvoker {

    private static final System.Logger LOGGER = System.getLogger(ToolInvoker.class.getName());

    private final List<ToolCallListener> listeners;
    private final int maxResultChars;
    private final Clock clock;

    /**
     * @param listeners      监听器
     * @param maxResultChars 结果最大字符数，超出截断
     * @param clock          时钟
     */
    public ToolInvoker(List<? extends ToolCallListener> listeners, int maxResultChars, Clock clock) {
        this.listeners = List.copyOf(listeners);
        if (maxResultChars <= 0) {
            throw new IllegalArgumentException("maxResultChars must be positive");
        }
        this.maxResultChars = maxResultChars;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 执行工具。
     */
    public Result invoke(String channel, ToolCallback tool, String argumentsJson) {
        return run(channel, tool, () -> tool.call(argumentsJson), true);
    }

    /**
     * 登记确认之前检查一次调用，见 {@link ToolCallback#check}。
     *
     * @return 不能执行的原因；检查通过时为空
     * @since 4.4.0
     */
    public Optional<Result> check(String channel, ToolCallback tool, String argumentsJson) {
        Result result = run(channel, tool, () -> {
            tool.check(argumentsJson);
            return "";
        }, false);
        return result.error() ? Optional.of(result) : Optional.empty();
    }

    private Result run(String channel, ToolCallback tool, Supplier<String> action, boolean publishSuccess) {
        long start = System.nanoTime();
        String text;
        boolean error = true;
        try {
            text = action.get();
            text = text == null ? "" : text;
            error = false;
        } catch (ToolArgumentException | BizException e) {
            text = String.valueOf(e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.log(System.Logger.Level.WARNING, "AI tool '" + tool.spec().name() + "' failed", e);
            text = "tool execution failed";
        }
        if (text.length() > maxResultChars) {
            text = text.substring(0, maxResultChars) + "...(truncated)";
        }
        if (error || publishSuccess) {
            publish(channel, tool.spec().name(),
                    error ? ToolCallEvent.Outcome.FAILURE : ToolCallEvent.Outcome.SUCCESS,
                    Duration.ofNanos(System.nanoTime() - start));
        }
        return new Result(text, error);
    }

    /**
     * 通知监听器一次没有执行的调用（等待确认、被拒绝）。
     */
    void publish(String channel, String tool, ToolCallEvent.Outcome outcome, Duration duration) {
        CallContext context = CallContext.capture();
        ToolCallEvent event = new ToolCallEvent(tool, channel, outcome, duration, context.tenantId(),
                context.userId(), context.traceId(), clock.instant());
        for (ToolCallListener listener : listeners) {
            try {
                listener.onToolCall(event);
            } catch (RuntimeException e) {
                LOGGER.log(System.Logger.Level.WARNING, "tool call listener failed", e);
            }
        }
    }

    /**
     * 执行结果。
     *
     * @param text  结果文本，或可以展示给模型的错误信息
     * @param error 是否失败
     */
    public record Result(String text, boolean error) {
    }
}
