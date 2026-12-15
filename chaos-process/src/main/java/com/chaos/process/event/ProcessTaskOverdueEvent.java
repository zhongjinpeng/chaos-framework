package com.chaos.process.event;

import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessTask;

/**
 * 任务超过办理时限。每个任务只发一次；由业务决定提醒、升级还是自动转办。
 *
 * @param instance 实例
 * @param task 超时任务
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTaskOverdueEvent(ProcessInstance instance, ProcessTask task) implements ProcessEvent {
}
