package com.chaos.ai.assistant;

/**
 * 等待用户确认的工具调用。界面上应展示工具说明与参数，让用户决定是否执行。
 *
 * @param id            调用 ID，确认时传回
 * @param name          工具名称
 * @param argumentsJson 模型生成的参数
 * @param description   工具说明
 * @author Michael
 * @since 4.1.0
 */
public record PendingToolCall(String id, String name, String argumentsJson, String description) {
}
