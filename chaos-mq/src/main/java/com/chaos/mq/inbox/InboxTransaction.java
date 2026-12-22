package com.chaos.mq.inbox;

import java.util.function.BooleanSupplier;

/**
 * Inbox 使用的本地事务端口：在一个事务内执行动作，动作抛出异常时回滚。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface InboxTransaction {

    /**
     * 在事务内执行动作并返回其结果；当前线程已有事务时应加入该事务。
     *
     * @param action 动作
     * @return 动作的返回值
     */
    boolean execute(BooleanSupplier action);
}
