package com.chaos.process.event;

import com.chaos.process.ProcessInstance;

/**
 * 流程到达结束节点。业务按 {@code instance().endNodeKey()} 判断结果（如 approved / rejected）更新单据。
 *
 * @param instance 已完成的实例
 * @author Michael
 * @since 1.0.0
 */
public record ProcessCompletedEvent(ProcessInstance instance) implements ProcessEvent {
}
