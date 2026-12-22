package com.chaos.ai;

import com.chaos.core.exception.ErrorCode;

/**
 * 模型调用错误码。HTTP 状态按 {@code ErrorCodeConventions} 的后缀约定：
 * {@code _RATE_LIMITED} 429、{@code _TIMEOUT}/{@code _UNAVAILABLE} 503、{@code _FORBIDDEN} 403，其余 500。
 *
 * <p>默认消息只描述错误类别，不包含厂商返回的原始信息；原始信息见 {@link AiException#providerDetail()}，只写日志。</p>
 *
 * @author Michael
 * @since 4.1.0
 */
public enum AiErrorCode implements ErrorCode {

    /** 厂商限流或配额用尽。 */
    AI_RATE_LIMITED("model service is rate limited, please retry later"),
    /** 连接或响应超时。 */
    AI_TIMEOUT("model service timed out"),
    /** 厂商服务端错误或网络不可达。 */
    AI_UNAVAILABLE("model service is unavailable"),
    /** 输入或输出未通过厂商的内容安全审核。 */
    AI_CONTENT_FORBIDDEN("content was rejected by the model service safety policy"),
    /** 模型不支持请求用到的能力（工具调用、流式输出等）。 */
    AI_CAPABILITY_UNSUPPORTED("the configured model does not support this capability"),
    /** 超出本系统为租户或用户设置的 token 配额（不是厂商限流），配额周期结束前重试没有意义。 */
    AI_QUOTA_RATE_LIMITED("AI usage quota exceeded"),
    /** 模型输出无法解析为要求的结构，修复重试后仍不符合。 */
    AI_OUTPUT_INVALID("model output does not match the required structure"),
    /** 鉴权失败、请求被拒绝或响应无法解析等其它错误，通常是配置问题。 */
    AI_PROVIDER_ERROR("model service call failed");

    private final String message;

    AiErrorCode(String message) {
        this.message = message;
    }

    @Override
    public String code() {
        return name();
    }

    @Override
    public String message() {
        return message;
    }
}
