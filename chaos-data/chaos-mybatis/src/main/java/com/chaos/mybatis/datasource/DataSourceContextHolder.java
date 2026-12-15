package com.chaos.mybatis.datasource;

import com.chaos.core.context.ContextAccessor;
import com.chaos.core.context.ContextPropagation;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * 支持嵌套调用栈与跨线程传播的动态数据源上下文持有者。
 *
 * <p>采用双端队列维护嵌套路由栈（例如主库事务内调用 {@code PROPAGATION_REQUIRES_NEW} 从库/归档库查询后自动弹栈恢复），
 * 并注册到 {@link ContextPropagation} 以保障虚拟线程与异步任务上下文安全清理。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class DataSourceContextHolder {

    private static final ThreadLocal<Deque<String>> ROUTE_STACK = new ThreadLocal<>();

    private static final ContextAccessor<Deque<String>> ACCESSOR = new ContextAccessor<>() {
        @Override
        public Deque<String> capture() {
            Deque<String> current = ROUTE_STACK.get();
            return current == null || current.isEmpty() ? null : new ArrayDeque<>(current);
        }

        @Override
        public Scope restore(Deque<String> snapshot) {
            Deque<String> previous = capture();
            if (snapshot != null && !snapshot.isEmpty()) {
                ROUTE_STACK.set(new ArrayDeque<>(snapshot));
            } else {
                ROUTE_STACK.remove();
            }
            return () -> {
                if (previous != null && !previous.isEmpty()) {
                    ROUTE_STACK.set(previous);
                } else {
                    ROUTE_STACK.remove();
                }
            };
        }

        @Override
        public void clear() {
            ROUTE_STACK.remove();
        }
    };

    static {
        ContextPropagation.register(ACCESSOR);
    }

    private DataSourceContextHolder() {
    }

    /**
     * 压入新的数据源路由键并返回可自动关闭的恢复句柄。
     *
     * @param dataSourceKey 非空数据源标识
     * @return 关闭时自动弹出栈顶路由键的作用域
     */
    public static RouteScope push(String dataSourceKey) {
        if (dataSourceKey == null || dataSourceKey.isBlank()) {
            throw new IllegalArgumentException("dataSourceKey must not be blank");
        }
        String normalized = dataSourceKey.strip();
        Deque<String> stack = ROUTE_STACK.get();
        if (stack == null) {
            stack = new ArrayDeque<>(4);
            ROUTE_STACK.set(stack);
        }
        stack.push(normalized);
        return () -> popCurrent();
    }

    /**
     * 读取当前栈顶生效的数据源路由键。
     *
     * @return 当前数据源路由键；未指定时返回 {@link Optional#empty()}
     */
    public static Optional<String> peek() {
        Deque<String> stack = ROUTE_STACK.get();
        return stack == null || stack.isEmpty() ? Optional.empty() : Optional.ofNullable(stack.peek());
    }

    /**
     * 清空当前线程全部数据源路由栈。
     */
    public static void clear() {
        ROUTE_STACK.remove();
    }

    private static void popCurrent() {
        Deque<String> stack = ROUTE_STACK.get();
        if (stack == null) {
            return;
        }
        stack.pollFirst();
        if (stack.isEmpty()) {
            ROUTE_STACK.remove();
        }
    }

    /**
     * 数据源路由作用域句柄。
     */
    @FunctionalInterface
    public interface RouteScope extends AutoCloseable {
        @Override
        void close();
    }
}
