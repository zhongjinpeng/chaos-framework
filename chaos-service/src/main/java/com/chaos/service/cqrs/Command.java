package com.chaos.service.cqrs;

/**
 * CQRS 写模型命令（Command）契约。
 *
 * <p>代表一次改变系统业务状态的写操作意图（例如 {@code CreateOrderCommand}）。简单 CRUD 场景无需强制引入，
 * 复杂聚合写读分离场景可通过 {@link CommandBus} 分发至对应的 {@link CommandHandler} 执行。</p>
 *
 * @param <R> 命令执行返回结果类型（无返回值时可使用 {@link Void}）
 * @author Michael
 * @since 1.0.0
 */
public interface Command<R> {
}
