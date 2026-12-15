package com.chaos.service.cqrs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 基于内存哈希路由表的轻量级 {@link QueryBus} 默认实现。
 *
 * @author Michael
 * @since 1.0.0
 */
public class SpringQueryBus implements QueryBus {

    private final Map<Class<?>, QueryHandler<?, ?>> handlers;

    /**
     * 使用已注册的查询处理器列表构造查询总线。
     *
     * @param handlerList 查询处理器集合
     */
    public SpringQueryBus(List<QueryHandler<?, ?>> handlerList) {
        Map<Class<?>, QueryHandler<?, ?>> map = new LinkedHashMap<>();
        if (handlerList != null) {
            for (QueryHandler<?, ?> handler : handlerList) {
                Class<?> type = Objects.requireNonNull(handler.queryType(), "queryType must not be null");
                QueryHandler<?, ?> previous = map.put(type, handler);
                if (previous != null) {
                    throw new IllegalStateException("Duplicate QueryHandler registered for " + type.getName()
                            + ": " + previous.getClass().getName() + " and " + handler.getClass().getName());
                }
            }
        }
        this.handlers = Map.copyOf(map);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R, Q extends Query<R>> R ask(Q query) {
        Objects.requireNonNull(query, "query must not be null");
        QueryHandler<Q, R> handler = (QueryHandler<Q, R>) handlers.get(query.getClass());
        if (handler == null) {
            throw new IllegalArgumentException("No QueryHandler registered for " + query.getClass().getName());
        }
        return handler.handle(query);
    }
}
