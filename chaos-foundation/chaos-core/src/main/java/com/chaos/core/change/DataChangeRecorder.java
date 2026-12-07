package com.chaos.core.change;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 收集当前线程在一个范围内发生的数据变更。
 *
 * <p>只在范围打开时收集（{@code @OperationLog} 会打开范围），没有范围时 {@link #active()} 为 {@code false}，
 * 持久层不会为了比较而额外查询，普通代码路径没有开销。范围可以嵌套，变更记入最内层范围。
 * 单个范围最多保留 {@value #MAX_CHANGES} 条，超出的丢弃并在 {@link Scope#truncated()} 中标记。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public final class DataChangeRecorder {

    /**
     * 单个范围最多保留的变更条数。
     */
    public static final int MAX_CHANGES = 50;

    private static final ThreadLocal<Deque<Scope>> SCOPES = ThreadLocal.withInitial(ArrayDeque::new);

    private DataChangeRecorder() {
    }

    /**
     * 打开一个收集范围，必须在 finally 中关闭。
     *
     * @return 范围
     */
    public static Scope open() {
        Scope scope = new Scope();
        SCOPES.get().push(scope);
        return scope;
    }

    /**
     * 当前线程是否有打开的收集范围。
     *
     * @return 有范围时返回 {@code true}
     */
    public static boolean active() {
        return !SCOPES.get().isEmpty();
    }

    /**
     * 记录变更；没有打开的范围时忽略。
     *
     * @param change 变更
     */
    public static void record(DataChange change) {
        Scope scope = SCOPES.get().peek();
        if (scope != null) {
            scope.add(change);
        }
    }

    /**
     * 收集范围。
     */
    public static final class Scope implements AutoCloseable {

        private final List<DataChange> changes = new ArrayList<>();

        private boolean truncated;

        private void add(DataChange change) {
            if (changes.size() < MAX_CHANGES) {
                changes.add(change);
            } else {
                truncated = true;
            }
        }

        /**
         * 已收集的变更。
         *
         * @return 变更
         */
        public List<DataChange> changes() {
            return List.copyOf(changes);
        }

        /**
         * 是否因超过上限丢弃了部分变更。
         *
         * @return 有丢弃时返回 {@code true}
         */
        public boolean truncated() {
            return truncated;
        }

        /**
         * 关闭范围。
         */
        @Override
        public void close() {
            Deque<Scope> scopes = SCOPES.get();
            scopes.remove(this);
            if (scopes.isEmpty()) {
                SCOPES.remove();
            }
        }
    }
}
