package com.chaos.ai;

/**
 * token 用量。厂商未返回的字段为 0。
 *
 * @param inputTokens     输入 token 数（含命中缓存的部分）
 * @param outputTokens    输出 token 数（含推理过程）
 * @param cacheReadTokens 输入中命中提示词缓存的 token 数
 * @author Michael
 * @since 4.1.0
 */
public record TokenUsage(long inputTokens, long outputTokens, long cacheReadTokens) {

    /** 未返回用量时使用。 */
    public static final TokenUsage EMPTY = new TokenUsage(0, 0, 0);

    public TokenUsage {
        if (inputTokens < 0 || outputTokens < 0 || cacheReadTokens < 0) {
            throw new IllegalArgumentException("token counts must not be negative");
        }
    }

    /**
     * 输入与输出合计。
     */
    /**
     * 两次用量相加。
     */
    public TokenUsage plus(TokenUsage other) {
        if (other == null) {
            return this;
        }
        return new TokenUsage(inputTokens + other.inputTokens, outputTokens + other.outputTokens,
                cacheReadTokens + other.cacheReadTokens);
    }

    public long totalTokens() {
        return inputTokens + outputTokens;
    }
}
