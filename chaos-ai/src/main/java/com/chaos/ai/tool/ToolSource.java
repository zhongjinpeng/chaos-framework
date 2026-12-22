package com.chaos.ai.tool;

import java.util.Collection;

/**
 * 工具来源扩展点：除 {@code @AiTool} 方法外，向 {@link ToolRegistry} 提供工具（知识库检索、外部 MCP 服务等）。
 *
 * @author Michael
 * @since 4.4.0
 */
@FunctionalInterface
public interface ToolSource {

    /**
     * 提供工具。注册表首次使用时调用一次。
     */
    Collection<? extends ToolCallback> tools();
}
