package com.chaos.ai.tool;

/**
 * 模型生成的工具参数不合法（缺少必填项、类型不匹配、不是 JSON）。消息会原样返回给模型，让它修正参数后重试，
 * 因此不要包含敏感信息。
 *
 * @author Michael
 * @since 4.1.0
 */
public class ToolArgumentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ToolArgumentException(String message) {
        super(message);
    }

    public ToolArgumentException(String message, Throwable cause) {
        super(message, cause);
    }
}
