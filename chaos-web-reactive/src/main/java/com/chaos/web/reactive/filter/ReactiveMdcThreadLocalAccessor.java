package com.chaos.web.reactive.filter;

import com.chaos.trace.log.MdcSupport;
import io.micrometer.context.ThreadLocalAccessor;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;

/**
 * 把 Reactor {@code Context} 中的 {@link ReactiveMdcContext} 桥接到 SLF4J MDC 的 Micrometer {@link ThreadLocalAccessor}。
 *
 * <p>开启 {@code Hooks.enableAutomaticContextPropagation()} 后，Reactor 在每次跨线程交付信号（包括
 * {@code Mono.fromFuture} 在业务线程池完成、第三方客户端回调线程等非 Reactor 调度器线程）时调用本访问器，
 * 使日志在任意线程都带上 trace、租户、用户等字段；离开时按后进先出恢复线程原有 MDC，不会把请求上下文遗留在线程池中。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class ReactiveMdcThreadLocalAccessor implements ThreadLocalAccessor<ReactiveMdcContext> {

    private static final ThreadLocal<Deque<Frame>> FRAMES = ThreadLocal.withInitial(ArrayDeque::new);

    @Override
    public Object key() {
        return ReactiveMdcContext.KEY;
    }

    @Override
    public ReactiveMdcContext getValue() {
        Frame current = FRAMES.get().peek();
        return current == null ? null : current.context();
    }

    @Override
    public void setValue(ReactiveMdcContext value) {
        FRAMES.get().push(new Frame(value, MdcSupport.copy()));
        value.applyToMdc();
    }

    /**
     * 目标上下文中没有请求 MDC 时清除框架字段，避免线程沿用上一个请求的 trace。
     */
    @Override
    public void setValue() {
        FRAMES.get().push(new Frame(null, MdcSupport.copy()));
        MdcSupport.clearFrameworkKeys();
    }

    @Override
    public void restore(ReactiveMdcContext previousValue) {
        popFrame();
    }

    @Override
    public void restore() {
        popFrame();
    }

    private static void popFrame() {
        Deque<Frame> frames = FRAMES.get();
        Frame frame = frames.poll();
        if (frames.isEmpty()) {
            FRAMES.remove();
        }
        if (frame != null) {
            MdcSupport.restore(frame.previousMdc());
        }
    }

    private record Frame(ReactiveMdcContext context, Map<String, String> previousMdc) {
    }
}
