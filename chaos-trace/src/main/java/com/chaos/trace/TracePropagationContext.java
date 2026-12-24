package com.chaos.trace;

import java.util.Objects;
import java.util.Optional;

/**
 * Trace 跨进程传播上下文。
 *
 * <p>保存当前请求解析得到的 W3C Trace Context、tracestate 和 baggage，供 Feign、MQ
 * 等出站通道继续透传。</p>
 *
 * @param w3cTraceContext W3C trace 上下文
 * @param traceState W3C tracestate 原始值
 * @param baggage W3C baggage 原始值
 * @author Michael
 * @since 1.0.0
 */
public record TracePropagationContext(
        W3cTraceContext w3cTraceContext,
        String traceState,
        String baggage
) {

    /**
     * 规范化请求头值，移除换行符避免响应头注入。
     */
    public TracePropagationContext {
        traceState = limitMembers(sanitize(traceState), MAX_TRACE_STATE_MEMBERS);
        baggage = limitMembers(sanitize(baggage), MAX_BAGGAGE_MEMBERS);
    }

    /**
     * 按来源是否可信创建入站传播上下文。
     *
     * <p>{@code tracestate} 与 {@code baggage} 会原样转发给所有下游服务。来自不可信对端（公网客户端）时丢弃：
     * 否则任何人都能往内网全链路塞自定义键值，下游若把 baggage 当业务上下文使用就是注入点。
     * {@code traceparent} 只影响 trace 关联，照常保留。</p>
     *
     * @param w3cTraceContext 当前 W3C trace 上下文
     * @param traceState 入站 tracestate
     * @param baggage 入站 baggage
     * @param trusted 直连对端是否可信
     * @return 传播上下文
     * @since 4.4.0
     */
    public static TracePropagationContext inbound(
            W3cTraceContext w3cTraceContext, String traceState, String baggage, boolean trusted) {
        return trusted
                ? new TracePropagationContext(w3cTraceContext, traceState, baggage)
                : new TracePropagationContext(w3cTraceContext, "", "");
    }

    /**
     * 创建空传播上下文。
     */
    public static TracePropagationContext empty() {
        return new TracePropagationContext(null, "", "");
    }

    /**
     * 获取 traceparent 请求头值。
     */
    public Optional<String> traceparent() {
        return w3cTraceContext == null ? Optional.empty() : Optional.of(w3cTraceContext.traceparent());
    }

    /**
     * 获取 tracestate 请求头值。
     */
    public Optional<String> traceStateValue() {
        return traceState.isBlank() ? Optional.empty() : Optional.of(traceState);
    }

    /**
     * 获取 baggage 请求头值。
     */
    public Optional<String> baggageValue() {
        return baggage.isBlank() ? Optional.empty() : Optional.of(baggage);
    }

    /**
     * 使用新的 W3C 上下文替换 traceparent，保留 tracestate 和 baggage。
     */
    public TracePropagationContext withW3cTraceContext(W3cTraceContext context) {
        return new TracePropagationContext(context, traceState, baggage);
    }

    /**
     * 移除控制字符并限制长度。
     *
     * <p>W3C 规定 tracestate 不超过 512 字符、baggage 不超过 8192 字节；这里统一使用 8192 作为上限，
     * 超长值直接丢弃而非截断，避免截断后产生语义错误的传播值。</p>
     */
    private static String sanitize(String value) {
        String sanitized = Objects.requireNonNullElse(value, "")
                .replaceAll("\\p{Cntrl}", "")
                .trim();
        return sanitized.length() > MAX_HEADER_LENGTH ? "" : sanitized;
    }

    /**
     * 成员数超过上限时整体丢弃（与超长处理一致）：截断会产生语义不完整的传播值。
     */
    private static String limitMembers(String value, int maxMembers) {
        if (value.isEmpty()) {
            return value;
        }
        int members = 1;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == ',' && ++members > maxMembers) {
                return "";
            }
        }
        return value;
    }

    private static final int MAX_HEADER_LENGTH = 8192;

    /**
     * W3C Trace Context 规定 tracestate 最多 32 个成员。
     */
    static final int MAX_TRACE_STATE_MEMBERS = 32;

    /**
     * W3C Baggage 要求至少支持 64 个成员，这里以 64 为上限。
     */
    static final int MAX_BAGGAGE_MEMBERS = 64;
}
