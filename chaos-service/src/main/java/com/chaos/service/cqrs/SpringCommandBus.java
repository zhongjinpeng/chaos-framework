package com.chaos.service.cqrs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 基于内存哈希路由表的轻量级 {@link CommandBus} 默认实现。
 *
 * <p>在启动阶段校验每种 {@link Command} 仅绑定唯一处理器，运行时以 {@code O(1)} 时间复杂度直接派发，无反射损耗。</p>
 *
 * @author Michael
 * @since 1.0.0
 */
public class SpringCommandBus implements CommandBus {

    private final Map<Class<?>, CommandHandler<?, ?>> handlers;

    /**
     * 使用已注册的命令处理器列表构造命令总线。
     *
     * @param handlerList 命令处理器集合
     */
    public SpringCommandBus(List<CommandHandler<?, ?>> handlerList) {
        Map<Class<?>, CommandHandler<?, ?>> map = new LinkedHashMap<>();
        if (handlerList != null) {
            for (CommandHandler<?, ?> handler : handlerList) {
                Class<?> type = Objects.requireNonNull(handler.commandType(), "commandType must not be null");
                CommandHandler<?, ?> previous = map.put(type, handler);
                if (previous != null) {
                    throw new IllegalStateException("Duplicate CommandHandler registered for " + type.getName()
                            + ": " + previous.getClass().getName() + " and " + handler.getClass().getName());
                }
            }
        }
        this.handlers = Map.copyOf(map);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R, C extends Command<R>> R dispatch(C command) {
        Objects.requireNonNull(command, "command must not be null");
        CommandHandler<C, R> handler = (CommandHandler<C, R>) handlers.get(command.getClass());
        if (handler == null) {
            throw new IllegalArgumentException("No CommandHandler registered for " + command.getClass().getName());
        }
        return handler.handle(command);
    }
}
