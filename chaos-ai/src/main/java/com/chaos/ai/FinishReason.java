package com.chaos.ai;

/**
 * 模型停止生成的原因。
 *
 * @author Michael
 * @since 4.1.0
 */
public enum FinishReason {
    /** 正常结束。 */
    STOP,
    /** 达到最大输出 token 数，内容被截断。 */
    LENGTH,
    /** 模型请求调用工具，等待调用方回传结果。 */
    TOOL_CALLS,
    /** 输出被厂商的内容安全策略拦截或模型拒答。 */
    CONTENT_FILTER,
    /** 其它或厂商未返回。 */
    OTHER
}
