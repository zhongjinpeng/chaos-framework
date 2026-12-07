package com.chaos.process.event;

import com.chaos.process.ProcessInstance;
import com.chaos.process.ProcessTask;

/**
 * 任务被转办或委派给新的办理人，可用于向新办理人发送待办提醒。
 *
 * @param instance 实例
 * @param task 转办或委派后的任务（{@code assigneeId} 为新办理人）
 * @param previousAssigneeId 原办理人
 * @param delegated 是否为委派（处理后回到原办理人）
 * @author Michael
 * @since 1.0.0
 */
public record ProcessTaskAssignedEvent(ProcessInstance instance, ProcessTask task, String previousAssigneeId,
        boolean delegated) implements ProcessEvent {
}
