package com.chaos.service.cqrs;

/**
 * CQRS 命令处理器契约（每种 {@link Command} 严格对应唯一处理器）。
 *
 * @param <C> 命令类型
 * @param <R> 返回结果类型
 * @author Michael
 * @since 1.0.0
 */
public interface CommandHandler<C extends Command<R>, R> {

    /**
     * 返回当前处理器负责处理的命令类型。
     *
     * @return 命令 {@link Class}
     */
    Class<C> commandType();

    /**
     * 执行写模型命令。
     *
     * @param command 命令对象
     * @return 命令执行结果
     */
    R handle(C command);
}
