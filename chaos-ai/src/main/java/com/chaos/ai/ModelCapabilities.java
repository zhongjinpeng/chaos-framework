package com.chaos.ai;

/**
 * 模型能力声明。
 *
 * <p>私有化部署的小模型常常不支持工具调用或图片输入。调用前按声明检查，
 * 把“模型不支持”变成发送前的明确错误，而不是厂商返回的含糊 400。</p>
 *
 * @param tools         是否支持工具调用（function calling）
 * @param streaming     是否支持流式输出
 * @param vision        是否支持图片输入
 * @param contextWindow 上下文窗口（token 数），0 表示未声明
 * @param structuredOutput 结构化输出方式
 * @author Michael
 * @since 4.1.0
 */
public record ModelCapabilities(boolean tools, boolean streaming, boolean vision, int contextWindow,
                                StructuredOutputMode structuredOutput) {

    /**
     * 默认能力：支持工具调用与流式输出，不支持图片，未声明上下文窗口。
     */
    public static final ModelCapabilities DEFAULT = new ModelCapabilities(true, true, false, 0);

    public ModelCapabilities {
        if (contextWindow < 0) {
            throw new IllegalArgumentException("contextWindow must not be negative");
        }
        structuredOutput = structuredOutput == null ? StructuredOutputMode.JSON_OBJECT : structuredOutput;
    }

    /**
     * 使用默认结构化输出方式 {@link StructuredOutputMode#JSON_OBJECT}。
     */
    public ModelCapabilities(boolean tools, boolean streaming, boolean vision, int contextWindow) {
        this(tools, streaming, vision, contextWindow, StructuredOutputMode.JSON_OBJECT);
    }
}
