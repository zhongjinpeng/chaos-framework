package com.chaos.process;

import com.chaos.core.annotation.Beta;

/**
 * 流程连线。
 *
 * <p>用户任务的出线按完成事件匹配；排他网关的出线按 {@code condition} 依次求值（定义顺序），
 * {@code condition} 为 {@code null} 的是默认分支。只有网关出线可以带条件。</p>
 *
 * @param sourceNodeKey 起点节点
 * @param event 事件：用户任务完成时的操作（如 approve），网关出线为分支名（记录在流转历史中）
 * @param targetNodeKey 终点节点
 * @param condition 网关条件，语法见 {@link ProcessCondition}；非网关出线必须为 {@code null}
 * @author Michael
 * @since 1.0.0
 */
@Beta
public record ProcessTransition(String sourceNodeKey, String event, String targetNodeKey, String condition) {

    /**
     * 创建无条件连线。
     *
     * @param sourceNodeKey 起点节点
     * @param event 事件
     * @param targetNodeKey 终点节点
     */
    public ProcessTransition(String sourceNodeKey, String event, String targetNodeKey) {
        this(sourceNodeKey, event, targetNodeKey, null);
    }

    /**
     * 校验必要标识与条件语法。
     */
    public ProcessTransition {
        if (sourceNodeKey == null || sourceNodeKey.isBlank()) {
            throw new IllegalArgumentException("Source node key must not be blank");
        }
        if (event == null || event.isBlank()) {
            throw new IllegalArgumentException("Process event must not be blank");
        }
        if (targetNodeKey == null || targetNodeKey.isBlank()) {
            throw new IllegalArgumentException("Target node key must not be blank");
        }
        if (condition != null) {
            ProcessCondition.parse(condition);
        }
    }
}
