package com.chaos.ai;

/**
 * 模型支持的结构化输出方式。
 *
 * @author Michael
 * @since 4.4.0
 */
public enum StructuredOutputMode {

    /** 原生 JSON Schema 约束（OpenAI、vLLM、新版 Claude 等），可靠性最高。 */
    JSON_SCHEMA,
    /** 只保证输出合法 JSON（DeepSeek、通义千问、智谱等），字段由提示词约束。Claude 没有该模式，按 {@link #PROMPT} 处理。 */
    JSON_OBJECT,
    /** 只用提示词约束，适用于不识别 {@code response_format} 的服务。 */
    PROMPT
}
