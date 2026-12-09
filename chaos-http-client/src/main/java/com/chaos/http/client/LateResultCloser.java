package com.chaos.http.client;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 单次受保护调用的结果交接点：保证调用方放弃（超时或中断）后才产生的可关闭结果一定被关闭。
 *
 * <p>{@code ResilienceExecutor} 在超时后只会 {@code cancel(true)} 后台任务；若底层 IO 不响应中断，
 * 后台线程仍可能在调用方放弃之后拿到响应。此时没有任何人持有该响应，池化连接就会泄漏。</p>
 *
 * <p>用法：后台任务拿到结果后先调用 {@link #deliver(AutoCloseable)}，返回 {@code false} 表示调用方已放弃、
 * 结果已被关闭，任务应直接结束；调用方在受保护调用以异常结束（超时、中断等）时调用 {@link #abandon()}，
 * 关闭已交付但未被取走的结果。双方通过一次 CAS 决出归属，结果恰好被关闭一次或交给调用方。</p>
 *
 * <p>正常成功路径上调用方不调用 {@link #abandon()}，结果原样返回，不受影响。</p>
 *
 * @param <T> 结果类型，必须可关闭
 * @author Michael
 * @since 1.0.0
 */
public final class LateResultCloser<T extends AutoCloseable> {

    private static final Object PENDING = new Object();

    private static final Object ABANDONED = new Object();

    private final AtomicReference<Object> state = new AtomicReference<>(PENDING);

    /**
     * 后台任务交付结果。
     *
     * @param result 调用结果，可为 {@code null}
     * @return {@code true} 表示结果已交给调用方；{@code false} 表示调用方已放弃，结果已被关闭
     */
    public boolean deliver(T result) {
        if (result == null) {
            return !isAbandoned();
        }
        if (state.compareAndSet(PENDING, result)) {
            return true;
        }
        closeQuietly(result);
        return false;
    }

    /**
     * 调用方放弃结果：关闭已交付但未被取走的结果，之后再交付的结果也会被立即关闭。
     */
    public void abandon() {
        Object previous = state.getAndSet(ABANDONED);
        if (previous != PENDING && previous != ABANDONED) {
            closeQuietly((AutoCloseable) previous);
        }
    }

    /**
     * 调用方是否已放弃。
     */
    public boolean isAbandoned() {
        return state.get() == ABANDONED;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 调用方已放弃，关闭失败无人可通知，仅保证尽力归还连接
        }
    }
}
