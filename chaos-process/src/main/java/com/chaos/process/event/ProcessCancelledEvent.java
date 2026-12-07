package com.chaos.process.event;

import com.chaos.process.ProcessInstance;

/**
 * 流程被撤回或取消。
 *
 * @param instance 已取消的实例
 * @param withdrawn 是否由发起人撤回；{@code false} 表示被管理员取消
 * @author Michael
 * @since 1.0.0
 */
public record ProcessCancelledEvent(ProcessInstance instance, boolean withdrawn) implements ProcessEvent {
}
