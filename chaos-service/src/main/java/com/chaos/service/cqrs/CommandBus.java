package com.chaos.service.cqrs;

/**
 * CQRS 命令总线端口。
 *
 * @author Michael
 * @since 1.0.0
 */
@FunctionalInterface
public interface CommandBus {

    /**
     * 分发命令至匹配的 {@link CommandHandler} 并返回执行结果。
     *
     * @param command 非空命令实例
     * @param <R> 结果类型
     * @param <C> 命令具体类型
     * @return 命令执行结果
     */
    <R, C extends Command<R>> R dispatch(C command);
}
