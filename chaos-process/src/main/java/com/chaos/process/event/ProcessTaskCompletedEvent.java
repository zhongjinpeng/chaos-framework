package com.chaos.process.event;

import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessTask;

/**
 * 任务已办理。
 *
 * @param instance 实例
 * @param task 已办理的任务，{@code completionEvent} 为办理操作
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTaskCompletedEvent(ProcessInstance instance, ProcessTask task) implements ProcessEvent {
}
