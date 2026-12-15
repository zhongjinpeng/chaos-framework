package com.chaos.process.event;

import com.chaos.process.ProcessInstance;

/**
 * 流程已发起。
 *
 * @param instance 实例
 * @author Michael
 * @since 1.0.0
 */
public record ProcessStartedEvent(ProcessInstance instance) implements ProcessEvent {
}
