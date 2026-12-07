package com.chaos.process.event;

import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessTask;

/**
 * 产生了新任务，可用于向审批人发送待办提醒。
 *
 * @param instance 实例
 * @param task 新任务
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTaskCreatedEvent(ProcessInstance instance, ProcessTask task) implements ProcessEvent {
}
